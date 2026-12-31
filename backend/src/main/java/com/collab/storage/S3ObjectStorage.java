package com.collab.storage;

import com.collab.common.CollabProperties;
import com.collab.common.StorageUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.NoSuchUploadException;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.InputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.Supplier;

/** Adapter for every S3-compatible store. Objects are private; only the backend holds credentials. */
@Component
public class S3ObjectStorage implements ObjectStorage {
    private static final Logger log = LoggerFactory.getLogger(S3ObjectStorage.class);

    private final S3Client s3;
    private final String bucket;

    public S3ObjectStorage(CollabProperties properties) {
        CollabProperties.Storage settings = properties.storage();
        bucket = settings.bucket();
        s3 = S3Client.builder().endpointOverride(settings.endpoint()).region(Region.of(settings.region())).forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(settings.accessKey(), settings.secretKey())))
                // We verify our own SHA-256 checksums; not every S3-compatible store knows the newer AWS ones.
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .httpClientBuilder(UrlConnectionHttpClient.builder().connectionTimeout(Duration.ofSeconds(3)).socketTimeout(Duration.ofSeconds(60)))
                .build();
    }

    /** Creates the bucket in development. In production it exists and the call changes nothing. */
    @EventListener(ApplicationReadyEvent.class)
    public void ensureBucket() {
        try {
            s3.headBucket(b -> b.bucket(bucket));
        } catch (S3Exception e) {
            if (e.statusCode() != 404) {
                log.warn("Cannot check bucket {}: {}", bucket, e.getMessage());
                return;
            }
            try {
                s3.createBucket(b -> b.bucket(bucket));
                log.info("Created bucket {}", bucket);
            } catch (SdkException race) {
                log.warn("Cannot create bucket {}: {}", bucket, race.getMessage());
            }
        } catch (SdkException e) {
            log.warn("Object storage is not reachable yet: {}", e.getMessage());
        }
    }

    @Override
    public void put(String key, Path file, String contentType) {
        call("store object", () -> s3.putObject(b -> b.bucket(bucket).key(key).contentType(contentType), RequestBody.fromFile(file)));
    }

    @Override
    public InputStream open(String key, long offset, long length) {
        if (length == 0) {
            return InputStream.nullInputStream();
        }
        return call("read object", () -> s3.getObject(b -> b.bucket(bucket).key(key).range("bytes=" + offset + "-" + (offset + length - 1))));
    }

    @Override
    public OptionalLong size(String key) {
        try {
            return OptionalLong.of(s3.headObject(b -> b.bucket(bucket).key(key)).contentLength());
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return OptionalLong.empty();
            }
            throw new StorageUnavailableException("Cannot inspect object", e);
        } catch (SdkException e) {
            throw new StorageUnavailableException("Cannot inspect object", e);
        }
    }

    @Override
    public void delete(String key) {
        call("delete object", () -> s3.deleteObject(b -> b.bucket(bucket).key(key)));
    }

    @Override
    public String startMultipart(String key, String contentType) {
        return call("start upload", () -> s3.createMultipartUpload(b -> b.bucket(bucket).key(key).contentType(contentType)).uploadId());
    }

    @Override
    public String putPart(String key, String uploadId, int number, Path file) {
        return call("store part", () -> s3.uploadPart(b -> b.bucket(bucket).key(key).uploadId(uploadId).partNumber(number), RequestBody.fromFile(file)).eTag());
    }

    @Override
    public void completeMultipart(String key, String uploadId, List<Part> parts, long expectedSize) {
        List<CompletedPart> completed = parts.stream().map(p -> CompletedPart.builder().partNumber(p.number()).eTag(p.id()).build()).toList();
        try {
            s3.completeMultipartUpload(b -> b.bucket(bucket).key(key).uploadId(uploadId).multipartUpload(m -> m.parts(completed)));
        } catch (NoSuchUploadException e) {
            // Either an earlier attempt completed it and its answer was lost, or the upload is gone.
            if (size(key).orElse(-1) != expectedSize) {
                throw new StorageUnavailableException("The upload no longer exists in object storage", e);
            }
        } catch (SdkException e) {
            throw new StorageUnavailableException("Cannot complete upload", e);
        }
    }

    @Override
    public void abortMultipart(String key, String uploadId) {
        try {
            s3.abortMultipartUpload(b -> b.bucket(bucket).key(key).uploadId(uploadId));
        } catch (NoSuchUploadException e) {
            log.debug("Upload of {} was already gone", key);
        } catch (SdkException e) {
            throw new StorageUnavailableException("Cannot abort upload", e);
        }
    }

    private static <T> T call(String action, Supplier<T> request) {
        try {
            return request.get();
        } catch (SdkException e) {
            throw new StorageUnavailableException("Cannot " + action, e);
        }
    }
}
