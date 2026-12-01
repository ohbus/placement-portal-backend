package com.subhrodip.placementportal.audit.privacy;

import io.micronaut.context.annotation.Value;
import io.micronaut.http.HttpStatus;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Singleton;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.net.URI;
import java.util.Locale;
import java.util.UUID;

@Singleton
public final class S3PrivateArtifactStore implements PrivateArtifactStore {
    private final String bucket;
    private final S3Client client;

    public S3PrivateArtifactStore(
            @Value("${placementportal.privacy.artifact-endpoint}") String endpoint,
            @Value("${placementportal.privacy.artifact-region}") String region,
            @Value("${placementportal.privacy.artifact-access-key}") String accessKey,
            @Value("${placementportal.privacy.artifact-secret-key}") String secretKey,
            @Value("${placementportal.privacy.artifact-bucket}") String bucket) {
        this.bucket = bucket;
        this.client = S3Client.builder()
                .endpointOverride(URI.create(endpoint))
                .region(Region.of(region))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey)))
                .forcePathStyle(true)
                .build();
    }

    @Override
    public void put(UUID artifactId, byte[] content, String format) {
        try {
            client.putObject(PutObjectRequest.builder()
                            .bucket(bucket)
                            .key(key(artifactId, format))
                            .contentType(contentType(format))
                            .contentLength((long) content.length)
                            .build(),
                    RequestBody.fromBytes(content));
        } catch (RuntimeException exception) {
            throw unavailable(exception);
        }
    }

    @Override
    public byte[] get(UUID artifactId, String format) {
        try {
            return client.getObjectAsBytes(GetObjectRequest.builder()
                    .bucket(bucket)
                    .key(key(artifactId, format))
                    .build()).asByteArray();
        } catch (NoSuchKeyException exception) {
            throw unavailable(exception);
        } catch (RuntimeException exception) {
            throw unavailable(exception);
        }
    }

    @Override
    public void delete(UUID artifactId, String format) {
        try {
            client.deleteObject(builder -> builder.bucket(bucket).key(key(artifactId, format)));
        } catch (RuntimeException exception) {
            throw unavailable(exception);
        }
    }

    @PreDestroy
    void close() {
        client.close();
    }

    private static String key(UUID artifactId, String format) {
        return "privacy-exports/" + artifactId + "." + format.toLowerCase(Locale.ROOT);
    }

    private static String contentType(String format) {
        return "CSV".equals(format) ? "text/csv" : "application/json";
    }

    private static PrivacyRuntimeException unavailable(RuntimeException exception) {
        return new PrivacyRuntimeException(HttpStatus.SERVICE_UNAVAILABLE,
                "PRIVACY_STORAGE_UNAVAILABLE", "private artifact storage unavailable");
    }
}
