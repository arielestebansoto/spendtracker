---
status: accepted
---

# The receipt queues are consumed with Spring Cloud AWS `@SqsListener`

ADR 0001 deferred Spring Cloud AWS and kept `SqsQueuePoller`, a hand-written long-polling loop on the AWS SDK. `@SqsListener` is the usual way to consume SQS in a Spring app: the library runs the polling, the threads, the deletion and the shutdown, and the app keeps only the method that handles one message.

A spike (#157) moved the extraction queue to `@SqsListener` (`ReceiptExtractionListener`) while enrichment kept the poller, and compared the two against the dev queues. Both queues now use `@SqsListener`: enrichment (`SpendEnrichmentListener`) followed, and `SqsQueuePoller` is gone.

The listener is set up to behave like the poller, because the library's defaults do not:

- **One message at a time, one per poll** (`maxConcurrentMessages = 1`, `maxMessagesPerPoll = 1`). The defaults are 10 and 10 per queue: up to 20 stages at once across the two queues, each loading a Receipt of up to 5 MB into a 256 MB heap, competing with the HTTP requests for 5 database connections, and sending bursts of Textract and Bedrock calls against the AI quotas. Running in parallel would be safe, because the claim and its fencing token keep two workers off the same Spend (ADR 0002); one at a time is a capacity choice for this volume.
- **20 s long polling** (`pollTimeoutSeconds = 20`); the default is 10 s.
- **No `messageVisibilitySeconds`**, so the queue's own 120 s visibility timeout stays in charge, together with `CLAIM_LEASE` and the cleanup threshold (`docs/sqs-provisioning.md`).
- **The default `ON_SUCCESS` acknowledgement**: the message is deleted only when the method returns, and an exception leaves it for SQS to redeliver. A malformed body is caught and the method returns, so it is deleted at once instead of retried into the DLQ, as before.
- **A named container** (`id`), so its threads show the queue in the logs (`receipt-extraction-1`) instead of `sqsListenerEndpointContainer#0-1`.

The receive count comes from the `SqsHeaders.MessageSystemAttributes.SQS_APPROXIMATE_RECEIVE_COUNT` header and the message id from `SqsHeaders.SQS_RAW_MESSAGE_ID_HEADER`. `MessageSystemAttributes.MESSAGE_ID` looks right but is set only on send results: asked for as a `@Header`, which is required by default, it would fail every message before the method runs.

Checked in dev. The first four cases behave as the poller did. The last three used a temporary pause in the listener, never committed, to make a message last long enough to watch, and the shutdown signals were sent by hand the way `docker stop` sends them: `SIGTERM`, then `SIGKILL` 10 s later.

| Case | Result |
| --- | --- |
| A Receipt end to end | `PROCESSED`; the message is deleted |
| Malformed body | `sqs_message_malformed` with the SQS message id; deleted, nothing in the DLQ |
| Missing Spend, a stale delivery (ADR 0002) | `receipt_extraction_dropped status=MISSING`; deleted |
| Extraction fails on every attempt (Textract timeout) | Not deleted; redelivered about 120 s apart; the third attempt has `lastAttempt=true` and marks the Spend `FAILED`; then the DLQ |
| Three messages at once | One in flight; the other two wait in SQS, not fetched early. With `maxConcurrentMessages = 3` all three ran at the same time |
| `SIGTERM` during a 5 s message | The message finishes and is deleted, then the containers stop and the app exits. The thread is not interrupted; the poller's `stop()` interrupted it |
| `SIGKILL` 10 s after `SIGTERM`, during a 30 s message | Not deleted. After a restart it is redelivered with receive count 2 and the Spend reaches `PROCESSED` |

## Considered Options

- **Keep `SqsQueuePoller`**: rejected. It behaves the same in every case above, but it is code the project maintains for what a standard library already does, and its tests cover only the loop it wrote.
- **`@SqsListener` with the library's defaults**: rejected, for the reasons in the settings above.

## Consequences

- A new dependency, `spring-cloud-aws-starter-sqs`. Its BOM, `spring-cloud-aws-dependencies`, replaces the AWS SDK BOM and sets the version of every `software.amazon.awssdk` module (2.57.0 with 4.2.2). Spring Cloud AWS 4.0 to 4.2 target Spring Boot 4.0, and 4.3 targets Boot 4.2, so it is upgraded together with Boot.
- The starter auto-configures its own `SqsAsyncClient`, with the region and credentials from the AWS default chains, like the other AWS clients (`docs/aws-iam.md`). The publisher kept its own `SqsClient` until ADR 0008 moved it to the library's `SqsTemplate`. Tests turn the auto-configuration off with `spring.cloud.aws.sqs.enabled: false`, as `app.sqs.polling-enabled: false` keeps the listeners and pollers off.
- A failed attempt is logged twice: `receipt_extraction_failed` with its stack trace, and the library's `ERROR` "Error processing message <id>" with a longer one, which names neither the Spend nor the attempt. The poller wrote one `WARN` line with both. #202 tracks it, and #203 reviews logging across the app.
- A deploy stops the backend with `docker stop`. The library stops taking messages and waits up to 20 s for the one in progress, and a stage usually takes a few seconds, so it finishes and is deleted. A stage still running when Docker kills the container 10 s later is cut off: its message stays in the queue and is redelivered after the visibility timeout, and the stage runs again or resumes (ADR 0002). Nothing is lost; that Spend is only up to about two minutes later.
- No IAM change: the listener uses the SQS actions the poller already had (`docs/sqs-provisioning.md`).
