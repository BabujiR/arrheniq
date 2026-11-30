package com.arrheniq.reporting;

import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ChecksumAlgorithm;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.ObjectLockMode;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.time.Clock;
import java.time.Duration;
import java.util.Base64;

/**
 * Documents in S3-compatible storage with Object Lock (ADR 0020): each object is written once with
 * {@code If-None-Match: *}, locked until its retention date, and sent with its SHA-256 checksum so the store
 * refuses a corrupted upload.
 */
final class S3DocumentStore implements DocumentStore {

    private final S3Client s3;
    private final String bucket;
    private final ObjectLockMode mode;
    private final Duration retention;
    private final Clock clock;
    private volatile boolean bucketChecked;
    private final boolean createBucket;

    S3DocumentStore(S3Client s3, DocumentProperties props, Clock clock) {
        this.s3 = s3;
        this.bucket = props.bucket();
        this.mode = ObjectLockMode.fromValue(props.lockMode());
        if (this.mode == ObjectLockMode.UNKNOWN_TO_SDK_VERSION) {
            throw new IllegalStateException("arrheniq.documents.lock-mode must be COMPLIANCE or GOVERNANCE");
        }
        this.retention = Duration.ofDays(props.retentionDays());
        this.createBucket = props.createBucket();
        this.clock = clock;
    }

    @Override
    public void put(String key, byte[] content, String contentType, byte[] sha256) {
        ensureBucket();
        s3.putObject(PutObjectRequest.builder()
                        .bucket(bucket)
                        .key(key)
                        .contentType(contentType)
                        .ifNoneMatch("*")
                        .checksumAlgorithm(ChecksumAlgorithm.SHA256)
                        .checksumSHA256(Base64.getEncoder().encodeToString(sha256))
                        .objectLockMode(mode)
                        .objectLockRetainUntilDate(clock.instant().plus(retention))
                        .build(),
                RequestBody.fromBytes(content));
    }

    @Override
    public byte[] get(String key) {
        ResponseBytes<GetObjectResponse> object = s3.getObjectAsBytes(GetObjectRequest.builder()
                .bucket(bucket).key(key).build());
        return object.asByteArray();
    }

    /** Closes the HTTP client (Spring calls it at shutdown). */
    public void close() {
        s3.close();
    }

    /** Local only ({@code create-bucket}): creates the bucket with Object Lock when it is missing. */
    private void ensureBucket() {
        if (bucketChecked || !createBucket) {
            return;
        }
        try {
            s3.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
        } catch (NoSuchBucketException e) {
            s3.createBucket(CreateBucketRequest.builder().bucket(bucket).objectLockEnabledForBucket(true).build());
        } catch (S3Exception e) {
            if (e.statusCode() != 404) {
                throw e;
            }
            s3.createBucket(CreateBucketRequest.builder().bucket(bucket).objectLockEnabledForBucket(true).build());
        }
        bucketChecked = true;
    }
}
