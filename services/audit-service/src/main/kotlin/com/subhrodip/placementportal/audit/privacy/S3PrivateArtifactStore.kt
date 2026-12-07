package com.subhrodip.placementportal.audit.privacy

import io.micronaut.context.annotation.Value
import io.micronaut.http.HttpStatus
import jakarta.annotation.PreDestroy
import jakarta.inject.Singleton
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import java.net.URI
import java.util.Locale
import java.util.UUID

@Singleton
class S3PrivateArtifactStore(
    @Value("${'$'}{placementportal.privacy.artifact-endpoint}") endpoint: String,
    @Value("${'$'}{placementportal.privacy.artifact-region}") region: String,
    @Value("${'$'}{placementportal.privacy.artifact-access-key}") accessKey: String,
    @Value("${'$'}{placementportal.privacy.artifact-secret-key}") secretKey: String,
    @Value("${'$'}{placementportal.privacy.artifact-bucket}") private val bucket: String,
) : PrivateArtifactStore {
    private val client = S3Client.builder()
        .endpointOverride(URI.create(endpoint))
        .region(Region.of(region))
        .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey)))
        .forcePathStyle(true)
        .build()

    override fun put(artifactId: UUID, content: ByteArray, format: String) {
        try {
            client.putObject(
                PutObjectRequest.builder().bucket(bucket).key(key(artifactId, format))
                    .contentType(contentType(format)).contentLength(content.size.toLong()).build(),
                RequestBody.fromBytes(content),
            )
        } catch (exception: RuntimeException) {
            throw unavailable(exception)
        }
    }

    override fun get(artifactId: UUID, format: String): ByteArray = try {
        client.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket).key(key(artifactId, format)).build())
            .asByteArray()
    } catch (exception: NoSuchKeyException) {
        throw unavailable(exception)
    } catch (exception: RuntimeException) {
        throw unavailable(exception)
    }

    override fun delete(artifactId: UUID, format: String) {
        try {
            client.deleteObject { it.bucket(bucket).key(key(artifactId, format)) }
        } catch (exception: RuntimeException) {
            throw unavailable(exception)
        }
    }

    @PreDestroy
    fun close() = client.close()

    private fun key(artifactId: UUID, format: String) = "privacy-exports/$artifactId.${format.lowercase(Locale.ROOT)}"
    private fun contentType(format: String) = if (format == "CSV") "text/csv" else "application/json"
    private fun unavailable(exception: RuntimeException) = PrivacyRuntimeException(
        HttpStatus.SERVICE_UNAVAILABLE, "PRIVACY_STORAGE_UNAVAILABLE", "private artifact storage unavailable",
    )
}
