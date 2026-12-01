package com.subhrodip.placementportal.document;

import io.micronaut.context.annotation.Value;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Singleton;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Singleton
public final class S3ObjectStore implements ObjectStore {
    private final String bucket;
    private final S3Client client;
    private final S3Presigner presigner;

    public S3ObjectStore(
            @Value("${DOCUMENT_STORAGE_ENDPOINT:http://localhost:9000}") String endpoint,
            @Value("${DOCUMENT_STORAGE_REGION:us-east-1}") String region,
            @Value("${DOCUMENT_STORAGE_ACCESS_KEY:minioadmin}") String accessKey,
            @Value("${DOCUMENT_STORAGE_SECRET_KEY:example-only-change-me}") String secretKey,
            @Value("${DOCUMENT_STORAGE_BUCKET:private-documents}") String bucket) {
        this.bucket = bucket;
        StaticCredentialsProvider credentials = StaticCredentialsProvider.create(
                AwsBasicCredentials.create(accessKey, secretKey));
        URI endpointUri = URI.create(endpoint);
        this.client = S3Client.builder()
                .endpointOverride(endpointUri)
                .region(Region.of(region))
                .credentialsProvider(credentials)
                .forcePathStyle(true)
                .build();
        this.presigner = S3Presigner.builder()
                .endpointOverride(endpointUri)
                .region(Region.of(region))
                .credentialsProvider(credentials)
                .build();
    }

    @Override
    public void put(String objectKey, byte[] content, String contentType) {
        try {
            client.putObject(PutObjectRequest.builder()
                    .bucket(bucket)
                    .key(objectKey)
                    .contentType(contentType)
                    .contentLength((long) content.length)
                    .build(), RequestBody.fromBytes(content));
        } catch (RuntimeException exception) {
            throw new DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE);
        }
    }

    @Override
    public void delete(String objectKey) {
        try {
            client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(objectKey).build());
        } catch (RuntimeException ignored) {
            // The metadata remains unavailable; cleanup is retried by the operator workflow.
        }
    }

    @Override
    public DownloadCapability issueDownload(UUID documentId, String objectKey, Duration lifetime) {
        Instant expiresAt = Instant.now().plus(lifetime);
        try {
            PresignedGetObjectRequest request = presigner.presignGetObject(GetObjectPresignRequest.builder()
                    .signatureDuration(lifetime)
                    .getObjectRequest(GetObjectRequest.builder().bucket(bucket).key(objectKey).build())
                    .build());
            return new DownloadCapability(documentId, request.url().toString(), expiresAt);
        } catch (RuntimeException exception) {
            throw new DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE);
        }
    }

    @PreDestroy
    void close() {
        client.close();
        presigner.close();
    }
}
