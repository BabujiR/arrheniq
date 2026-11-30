package com.arrheniq.reporting;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;

import java.nio.file.Path;
import java.time.Clock;

/** The document store from {@code arrheniq.documents.store} (ADR 0020). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DocumentProperties.class)
class DocumentStoreConfiguration {

    @Bean
    DocumentStore documentStore(DocumentProperties props, Clock clock) {
        return switch (props.store()) {
            case "s3" -> new S3DocumentStore(s3(props), props, clock);
            case "filesystem" -> {
                Path path = props.path();
                if (path == null) {
                    throw new IllegalStateException("arrheniq.documents.path is required for the file-system store");
                }
                yield new FileSystemDocumentStore(path.toAbsolutePath().normalize());
            }
            default -> throw new IllegalStateException("arrheniq.documents.store must be s3 or filesystem, not "
                    + props.store());
        };
    }

    private static S3Client s3(DocumentProperties props) {
        S3ClientBuilder b = S3Client.builder().region(Region.of(props.region()));
        if (props.endpoint() != null) {
            b.endpointOverride(props.endpoint()).forcePathStyle(true);
        }
        String key = props.accessKey();
        String secret = props.secretKey();
        if (key != null && !key.isBlank() && secret != null && !secret.isBlank()) {
            b.credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(key, secret)));
        } else {
            b.credentialsProvider(DefaultCredentialsProvider.builder().build());
        }
        return b.build();
    }
}
