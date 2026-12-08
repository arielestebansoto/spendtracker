package com.arielsoto.spendtracker.receipt;

import com.arielsoto.spendtracker.aiusage.AiUsageLimitExceededException;
import com.arielsoto.spendtracker.aiusage.AiUsageService;
import com.arielsoto.spendtracker.category.Category;
import com.arielsoto.spendtracker.category.CategoryRepository;
import com.arielsoto.spendtracker.classifier.ClassifiedSpend;
import com.arielsoto.spendtracker.classifier.ClassifiedSpendResult;
import com.arielsoto.spendtracker.ocr.OcrResult;
import com.arielsoto.spendtracker.queue.ReceiptQueuePublisher;
import com.arielsoto.spendtracker.spend.FailureReason;
import com.arielsoto.spendtracker.spend.ProcessingStage;
import com.arielsoto.spendtracker.spend.Spend;
import com.arielsoto.spendtracker.spend.SpendItem;
import com.arielsoto.spendtracker.spend.SpendNotFoundException;
import com.arielsoto.spendtracker.spend.SpendRepository;
import com.arielsoto.spendtracker.spend.SpendStatus;
import com.arielsoto.spendtracker.storage.SpendReceiptStorageService;
import com.arielsoto.spendtracker.storage.StoredFile;
import com.arielsoto.spendtracker.user.UserApp;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Drives a Spend created from a Receipt through the asynchronous pipeline.
 * Upload runs in the HTTP request; the Extraction and Enrichment stages run in queue workers.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ReceiptProcessingService {

    private final SpendRepository spendRepository;
    private final ReceiptMetadataRepository receiptMetadataRepository;
    private final CategoryRepository categoryRepository;
    private final ReceiptExtractionService extractionService;
    private final ReceiptEnrichmentService enrichmentService;
    private final AiUsageService aiUsageService;
    private final SpendReceiptStorageService storageService;
    private final ReceiptQueuePublisher queuePublisher;
    private final ReceiptUploadRateLimiter uploadRateLimiter;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;

    // Shorter than the work queues' visibility timeout (120 s, see docs/sqs-provisioning.md), so a
    // redelivery after a worker died can resume, but longer than the gap between duplicate deliveries.
    // The AWS client timeouts (app.aws.textract, spring.ai.bedrock.aws.timeout, app.storage.s3) keep each
    // stage within it.
    private static final Duration CLAIM_LEASE = Duration.ofSeconds(60);

    /**
     * Validates the file, the per-user upload limit and the AI quota, stores the image, creates a
     * PENDING Spend with provisional values and queues it for Extraction. Nothing is created if
     * validation fails.
     */
    public Spend uploadReceipt(UserApp user, MultipartFile file) {
        ReceiptFileType fileType = ReceiptValidator.validate(file);
        uploadRateLimiter.check(user);
        aiUsageService.validateAndPickStrategy(user);
        aiUsageService.validateBedrockUsage(user);

        Spend spend = Spend.builder()
            .user(user)
            .category(uncategorized())
            .description("Processing receipt...")
            .amount(BigDecimal.ZERO)
            .spendDate(LocalDate.now())
            .status(SpendStatus.PENDING)
            .build();
        spend = spendRepository.save(spend);

        try {
            StoredFile storedFile = storageService.store(
                user, spend.getId(), file, fileType.extension(), fileType.contentType()
            );
            spend.setReceiptKey(storedFile.key());
            spend.setReceiptContentType(storedFile.contentType());
            spend = spendRepository.save(spend);
        } catch (RuntimeException e) {
            spendRepository.delete(spend);
            throw e;
        }

        try {
            queuePublisher.publishForExtraction(spend.getId());
        } catch (RuntimeException e) {
            log.error("receipt_upload_publish_failed userId={} spendId={}", user.getId(), spend.getId(), e);
            spend.setStatus(SpendStatus.FAILED);
            spend = spendRepository.save(spend);
        }

        log.info("receipt_uploaded userId={} spendId={} status={}", user.getId(), spend.getId(), spend.getStatus());
        return spend;
    }

    /**
     * Retries a FAILED Spend: puts it back to PENDING and queues it for Extraction again, so the
     * whole pipeline restarts. Any other status is rejected, and so is an unreadable Receipt, which
     * would fail the same way again. If queueing fails the Spend goes back
     * to FAILED, so it never sits in PENDING without a message, and the error is reported.
     */
    public Spend retry(UserApp user, UUID spendId) {
        Spend spend = spendRepository.findByIdAndUserId(spendId, user.getId())
            .orElseThrow(SpendNotFoundException::new);
        if (spend.getStatus() != SpendStatus.FAILED) {
            throw new SpendNotRetryableException(spend.getStatus());
        }
        if (spend.getFailureReason() == FailureReason.UNREADABLE_RECEIPT) {
            throw SpendNotRetryableException.unreadableReceipt();
        }

        spend.setStatus(SpendStatus.PENDING);
        spend = spendRepository.save(spend);

        try {
            queuePublisher.publishForExtraction(spendId);
        } catch (RuntimeException e) {
            log.error("receipt_retry_publish_failed userId={} spendId={}", user.getId(), spendId, e);
            spend.setStatus(SpendStatus.FAILED);
            spendRepository.save(spend);
            throw e;
        }

        log.info("receipt_retried userId={} spendId={}", user.getId(), spendId);
        return spend;
    }

    /**
     * Extraction stage, run by the extraction queue worker. Moves the Spend to PROCESSING, reads
     * the image into raw text, stores it and queues the Spend for Enrichment.
     *
     * A message for a missing Spend, or one neither PENDING nor PROCESSING in the Extraction stage,
     * is a duplicate or stale delivery and is dropped. A Spend left PROCESSING in Extraction whose
     * claim is older than the lease means the worker died mid-stage, so the redelivery resumes it. The
     * Spend is claimed with a conditional UPDATE, so if two workers get the same message only one runs
     * the stage. The claim's token fences every later write of the stage, so a worker whose lease
     * expired and whose Spend was claimed by another stops without writing or publishing anything.
     * A failure rethrows so SQS redelivers: the Spend goes back to PENDING so the
     * redelivery is accepted, or to FAILED on the last attempt. Nothing is ever deleted.
     * Running out of AI quota is not retried: SQS cannot fix it. Neither is an unreadable Receipt: the
     * same file always gives the same result, so the Spend goes to FAILED for good on the first attempt.
     */
    public void processExtraction(UUID spendId, boolean lastAttempt) {
        Spend spend = spendRepository.findWithUserById(spendId).orElse(null);
        UUID claimToken = spend != null && isAwaitingExtraction(spend) ? claimForExtraction(spendId) : null;
        if (claimToken == null) {
            log.info("receipt_extraction_dropped spendId={} status={}",
                spendId, spend == null ? "MISSING" : spend.getStatus());
            return;
        }

        // Once the Spend is in Enrichment the token is spent, so publishing is outside the failure handling.
        if (extract(spend, claimToken, lastAttempt)) {
            queuePublisher.publishForEnrichment(spendId);
        }
    }

    // Returns true if the Spend was moved to Enrichment, false if the worker was displaced or gave up.
    private boolean extract(Spend spend, UUID claimToken, boolean lastAttempt) {
        UUID spendId = spend.getId();
        try {
            OcrResult ocrResult = extractionService.extract(
                spend.getUser(), spendId, loadImage(spend), spend.getReceiptContentType()
            );
            if (completeExtraction(spend, claimToken, ocrResult)) {
                return true;
            }
            logDisplaced("extraction", spendId);
        } catch (AiUsageLimitExceededException e) {
            log.warn("receipt_extraction_ai_limit_exceeded spendId={} resourceType={}",
                spendId, e.getResourceType());
            releaseExtraction(spendId, claimToken, SpendStatus.FAILED);
        } catch (UnreadableReceiptException e) {
            log.warn("receipt_extraction_unreadable spendId={} reason={}", spendId, e.getMessage());
            if (spendRepository.markUnreadable(spendId, claimToken, LocalDateTime.now(clock)) == 0) {
                logDisplaced("extraction", spendId);
            }
        } catch (RuntimeException e) {
            log.error("receipt_extraction_failed spendId={} lastAttempt={}", spendId, lastAttempt, e);
            if (releaseExtraction(spendId, claimToken, lastAttempt ? SpendStatus.FAILED : SpendStatus.PENDING)) {
                throw e;
            }
        }
        return false;
    }

    // Returns the claim's fencing token, or null if another worker holds the Spend.
    private UUID claimForExtraction(UUID spendId) {
        UUID claimToken = UUID.randomUUID();
        LocalDateTime now = LocalDateTime.now(clock);
        int claimed = spendRepository.claimForExtraction(spendId, claimToken, now, now.minus(CLAIM_LEASE));
        return claimed == 1 ? claimToken : null;
    }

    // The stage change comes first and the raw text is stored in the same transaction, so a worker
    // whose claim was taken over writes nothing. Returns false in that case.
    private boolean completeExtraction(Spend spend, UUID claimToken, OcrResult ocrResult) {
        return Boolean.TRUE.equals(transactionTemplate.execute(status -> {
            if (spendRepository.advanceToEnrichment(spend.getId(), claimToken, LocalDateTime.now(clock)) == 0) {
                return false;
            }
            saveRawText(spend, ocrResult);
            return true;
        }));
    }

    // Returns false, after logging, if another worker has claimed the Spend since, so this one must stop.
    private boolean releaseExtraction(UUID spendId, UUID claimToken, SpendStatus status) {
        int released = spendRepository.releaseExtraction(spendId, claimToken, status, LocalDateTime.now(clock));
        if (released == 0) {
            logDisplaced("extraction", spendId);
        }
        return released == 1;
    }

    private void logDisplaced(String stage, UUID spendId) {
        log.warn("receipt_{}_displaced spendId={}", stage, spendId);
    }

    private boolean isAwaitingExtraction(Spend spend) {
        return spend.getStatus() == SpendStatus.PENDING
            || (spend.getStatus() == SpendStatus.PROCESSING && spend.getProcessingStage() == ProcessingStage.EXTRACTION);
    }

    /**
     * Enrichment stage, run by the enrichment queue worker. Turns the stored raw text into the
     * Spend's amount, date, description, items and Category, keeps the full Bedrock response and
     * marks the Spend PROCESSED. The AI quota is checked again here.
     *
     * A message for a missing Spend, or one not PROCESSING in the Enrichment stage, is a duplicate or
     * stale delivery and is dropped. The Spend is claimed like in Extraction, with a lease and a token
     * that fences the final write, so two workers with the same message run the stage once and a
     * displaced worker stops without writing. A failure rethrows so SQS redelivers; the Spend stays
     * PROCESSING and unclaimed, which the redelivery accepts, or goes to FAILED on the last attempt.
     * Nothing is ever deleted.
     * Running out of AI quota is not retried: SQS cannot fix it.
     */
    public void processEnrichment(UUID spendId, boolean lastAttempt) {
        Spend spend = spendRepository.findWithUserById(spendId).orElse(null);
        UUID claimToken = spend != null && isAwaitingEnrichment(spend) ? claimForEnrichment(spendId) : null;
        if (claimToken == null) {
            log.info("receipt_enrichment_dropped spendId={} status={}",
                spendId, spend == null ? "MISSING" : spend.getStatus());
            return;
        }

        try {
            applyEnrichment(spend, enrichmentService.enrich(spend.getUser(), rawTextOf(spend)));
            saveClaimed(spend, claimToken);
        } catch (AiUsageLimitExceededException e) {
            log.warn("receipt_enrichment_ai_limit_exceeded spendId={} resourceType={}",
                spendId, e.getResourceType());
            fail(spend, claimToken);
        } catch (RuntimeException e) {
            log.error("receipt_enrichment_failed spendId={} lastAttempt={}", spendId, lastAttempt, e);
            boolean owned = lastAttempt ? fail(spend, claimToken) : releaseEnrichment(spendId, claimToken);
            if (owned) {
                throw e;
            }
        }
    }

    // Returns the claim's fencing token, or null if another worker holds the Spend.
    private UUID claimForEnrichment(UUID spendId) {
        UUID claimToken = UUID.randomUUID();
        LocalDateTime now = LocalDateTime.now(clock);
        int claimed = spendRepository.claimForEnrichment(spendId, claimToken, now, now.minus(CLAIM_LEASE));
        return claimed == 1 ? claimToken : null;
    }

    // Confirming the claim and saving share a transaction, so a worker whose claim was taken over writes
    // nothing. The saved Spend is unclaimed. Returns false if displaced.
    private boolean saveClaimed(Spend spend, UUID claimToken) {
        boolean saved = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
            if (spendRepository.confirmClaim(spend.getId(), claimToken, LocalDateTime.now(clock)) == 0) {
                return false;
            }
            spend.setClaimToken(null);
            spendRepository.save(spend);
            return true;
        }));
        if (!saved) {
            logDisplaced("enrichment", spend.getId());
        }
        return saved;
    }

    // Returns false, after logging, if another worker has claimed the Spend since, so this one must stop.
    private boolean releaseEnrichment(UUID spendId, UUID claimToken) {
        boolean released = spendRepository.releaseEnrichment(spendId, claimToken) == 1;
        if (!released) {
            logDisplaced("enrichment", spendId);
        }
        return released;
    }

    private boolean isAwaitingEnrichment(Spend spend) {
        return spend.getStatus() == SpendStatus.PROCESSING && spend.getProcessingStage() == ProcessingStage.ENRICHMENT;
    }

    private String rawTextOf(Spend spend) {
        ReceiptMetadata metadata = spend.getReceiptMetadata();
        if (metadata == null || metadata.getRawOcrText() == null) {
            throw new ReceiptProcessingException("No raw OCR text stored for the receipt");
        }
        return metadata.getRawOcrText();
    }

    // Returns false if another worker has claimed the Spend since, so nothing was written.
    private boolean fail(Spend spend, UUID claimToken) {
        spend.setStatus(SpendStatus.FAILED);
        return saveClaimed(spend, claimToken);
    }

    // Everything is set on the loaded Spend and saved once, so the data and PROCESSED land together.
    private void applyEnrichment(Spend spend, ClassifiedSpendResult result) {
        ClassifiedSpend classified = result.classified();
        spend.setAmount(classified.amount());
        spend.setDescription(classified.description());
        if (classified.date() != null) {
            spend.setSpendDate(classified.date());
        }
        spend.setCategory(categoryFor(classified.category()));

        spend.getItems().clear();
        LocalDateTime now = LocalDateTime.now(clock);
        List<ClassifiedSpend.ClassifiedItem> items = classified.items();
        for (int position = 0; position < items.size(); position++) {
            spend.getItems().add(SpendItem.builder()
                .spend(spend)
                .description(items.get(position).description())
                .amount(items.get(position).amount())
                .position(position)
                .createdAt(now)
                .build());
        }

        spend.setUpdatedAt(now);
        spend.getReceiptMetadata().setRawResponse(result.rawResponse());
        spend.getReceiptMetadata().setClassifiedAt(now);
        spend.setStatus(SpendStatus.PROCESSED);
    }

    private Category categoryFor(String name) {
        if (name == null) {
            return uncategorized();
        }
        return categoryRepository.findByName(name).orElseGet(this::uncategorized);
    }

    private byte[] loadImage(Spend spend) {
        try {
            return storageService.getResource(spend.getReceiptKey()).getContentAsByteArray();
        } catch (IOException e) {
            throw new ReceiptProcessingException("Cannot read the receipt image", e);
        }
    }

    private void saveRawText(Spend spend, OcrResult ocrResult) {
        ReceiptMetadata metadata = receiptMetadataRepository.findBySpendId(spend.getId())
            .orElseGet(() -> ReceiptMetadata.builder()
                .spend(spend)
                .createdAt(LocalDateTime.now(clock))
                .build());
        metadata.setRawOcrText(ocrResult.rawText());
        metadata.setOcrConfidence(ocrResult.confidence());
        // A Retry re-runs Extraction, so any earlier Enrichment result no longer applies.
        metadata.setClassifiedAt(null);
        metadata.setRawResponse(null);
        receiptMetadataRepository.save(metadata);
    }

    private Category uncategorized() {
        return categoryRepository.findByName("Uncategorized")
            .orElseThrow(() -> new RuntimeException("Default 'Uncategorized' category not found"));
    }
}
