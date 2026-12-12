package com.arielsoto.spendtracker.storage;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import io.awspring.cloud.s3.ObjectMetadata;
import io.awspring.cloud.s3.S3Resource;
import io.awspring.cloud.s3.S3Template;
import lombok.extern.slf4j.Slf4j;

/**
 * Receipts in S3, through Spring Cloud AWS's S3Template (ADR 0007).
 */
@Service
@Slf4j
public class S3StorageService implements FileStorageService {

    private final S3Template s3Template;
    private final String bucketName;

    public S3StorageService(
        S3Template s3Template,
        S3Properties properties
    ) {
        this.s3Template = s3Template;
        this.bucketName = properties.bucketName();
    }

    @Override
    public StoredFile store(
        MultipartFile file,
        String key,
        String contentType
    ) {
        try (InputStream content = file.getInputStream()) {
            s3Template.upload(
                bucketName,
                key,
                content,
                ObjectMetadata.builder()
                    .contentType(contentType)
                    .build()
            );

            return new StoredFile(
                key,
                contentType,
                file.getSize()
            );

        } catch (IOException e) {
            throw new RuntimeException(
                "Failed to upload file to S3",
                e
            );
        }
    }

    // Reads the whole object here: the S3Resource from download calls S3 only when it is read, so this
    // keeps the call, and its errors, inside load.
    @Override
    public Resource load(String key) {
        try {
            byte[] data = s3Template.download(bucketName, key)
                .getContentAsByteArray();

            return new ByteArrayResource(data);

        } catch (IOException e) {
            throw new RuntimeException(
                "Failed to load file from S3: " + key,
                e
            );
        }
    }

    @Override
    public void deleteFile(String key) {
        s3Template.deleteObject(bucketName, key);
    }

    // listObjects returns at most 1000 objects (one ListObjectsV2 page), so this lists again until the
    // prefix is empty. It deletes one object per call: #225 decides how to delete large accounts.
    @Override
    public void deleteDirectory(String directory) {
        String prefix = directory.endsWith("/")
            ? directory
            : directory + "/";

        int deleted = 0;
        List<S3Resource> objects = s3Template.listObjects(bucketName, prefix);

        while (!objects.isEmpty()) {
            for (S3Resource object : objects) {
                // getFilename is the object's whole key
                s3Template.deleteObject(bucketName, object.getFilename());
            }
            deleted += objects.size();
            objects = s3Template.listObjects(bucketName, prefix);
        }

        log.info(
            "s3_delete_directory prefix={} totalObjects={}",
            prefix,
            deleted
        );
    }
}
