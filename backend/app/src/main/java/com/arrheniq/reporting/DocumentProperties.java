package com.arrheniq.reporting;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.net.URI;
import java.nio.file.Path;

/**
 * Where generated documents are stored ({@code arrheniq.documents.*}, ADR 0020).
 *
 * @param store         {@code s3} (S3-compatible with Object Lock: production, and RustFS locally) or
 *                      {@code filesystem} (write-once files; tests only)
 * @param bucket        the bucket, created with Object Lock enabled
 * @param endpoint      for an S3-compatible service other than AWS (e.g. RustFS); none = AWS
 * @param region        the S3 region
 * @param accessKey     static credentials (local only); none = the default AWS credential chain
 * @param secretKey     see accessKey
 * @param lockMode      Object Lock mode of each object: COMPLIANCE (production) or GOVERNANCE (local)
 * @param retentionDays how long each object is locked
 * @param createBucket  create the bucket with Object Lock if it is missing (local only)
 * @param path          the directory of the file-system store
 */
@ConfigurationProperties("arrheniq.documents")
public record DocumentProperties(
        @DefaultValue("s3") String store,
        @DefaultValue("arrheniq-documents") String bucket,
        @Nullable URI endpoint,
        @DefaultValue("us-east-1") String region,
        @Nullable String accessKey,
        @Nullable String secretKey,
        @DefaultValue("COMPLIANCE") String lockMode,
        @DefaultValue("3650") int retentionDays,
        @DefaultValue("false") boolean createBucket,
        @Nullable Path path) {
}
