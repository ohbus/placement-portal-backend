package com.subhrodip.placementportal.document

import io.micronaut.context.annotation.Value
import jakarta.annotation.PreDestroy
import jakarta.inject.Singleton
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.S3Configuration
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.util.UUID

@Singleton
class S3ObjectStore(
    @Value("${'$'}{DOCUMENT_STORAGE_ENDPOINT:http://localhost:9000}") endpoint: String,
    @Value("${'$'}{DOCUMENT_STORAGE_REGION:us-east-1}") region: String,
    @Value("${'$'}{DOCUMENT_STORAGE_ACCESS_KEY:minioadmin}") accessKey: String,
    @Value("${'$'}{DOCUMENT_STORAGE_SECRET_KEY:example-only-change-me}") secretKey: String,
    @Value("${'$'}{DOCUMENT_STORAGE_BUCKET:private-documents}") private val bucket: String,
) : ObjectStore {
    private val client = S3Client.builder().endpointOverride(URI.create(endpoint)).region(Region.of(region))
        .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey)))
        .forcePathStyle(true).build()
    private val presigner = S3Presigner.builder().endpointOverride(URI.create(endpoint)).region(Region.of(region))
        .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey)))
        .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build()).build()

    override fun put(objectKey: String, content: ByteArray, contentType: String) {
        try { client.putObject(PutObjectRequest.builder().bucket(bucket).key(objectKey).contentType(contentType).contentLength(content.size.toLong()).build(), RequestBody.fromBytes(content)) }
        catch (_: RuntimeException) { throw DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE) }
    }

    override fun delete(objectKey: String) {
        try { client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(objectKey).build()) }
        catch (_: RuntimeException) { throw DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE) }
    }

    override fun issueDownload(documentId: UUID, objectKey: String, lifetime: Duration): DownloadCapability {
        val expiresAt = Instant.now().plus(lifetime)
        return try {
            val request = presigner.presignGetObject(GetObjectPresignRequest.builder().signatureDuration(lifetime)
                .getObjectRequest(GetObjectRequest.builder().bucket(bucket).key(objectKey).build()).build())
            DownloadCapability(documentId, request.url().toString(), expiresAt)
        } catch (_: RuntimeException) { throw DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE) }
    }

    @PreDestroy fun close() { client.close(); presigner.close() }
}
