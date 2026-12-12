package com.arielsoto.spendtracker.storage;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.NotBlank;

import java.time.Duration;

// The S3Client exists even without a bucket (ADR 0007), so a missing S3_BUCKET_NAME stops the app here,
// at startup, instead of failing the first upload.
@ConfigurationProperties(prefix = "app.storage.s3")
@Validated
public record S3Properties(
    @NotBlank String bucketName,
    Duration apiCallTimeout
) {}
