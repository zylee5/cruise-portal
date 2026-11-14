package com.cruiseportal.dining;

import java.net.URI;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;

@Component
class S3MenuStorage implements MenuStorage, AutoCloseable {
    private final String endpoint;
    private final String key;
    private final String secret;
    private final String bucket;
    private S3Client client;
    private boolean ready;

    S3MenuStorage(@Value("${dining.files.endpoint:}") String endpoint, @Value("${dining.files.access-key:}") String key,
            @Value("${dining.files.secret-key:}") String secret, @Value("${dining.files.bucket:cruise-menu-files}") String bucket) {
        this.endpoint = endpoint;
        this.key = key;
        this.secret = secret;
        this.bucket = bucket;
    }

    @EventListener(ApplicationReadyEvent.class)
    void startup() {
        if (!endpoint.isBlank()) {
            try {
                client();
            } catch (RuntimeException unavailable) {
                // Storage can start after the backend. The next operation retries initialization.
            }
        }
    }

    private synchronized S3Client client() {
        if (client == null) {
            if (endpoint.isBlank() || key.isBlank() || secret.isBlank()) {
                throw new IllegalStateException("Menu storage credentials are unavailable.");
            }
            client = S3Client.builder().endpointOverride(URI.create(endpoint)).region(Region.US_EAST_1)
                    .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(key, secret)))
                    // Use fixed-length signed requests. Optional AWS checksum trailers are not portable to S3 gateways.
                    .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                    .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).chunkedEncodingEnabled(false).build())
                    .httpClientBuilder(UrlConnectionHttpClient.builder()
                            .connectionTimeout(Duration.ofSeconds(5)).socketTimeout(Duration.ofSeconds(20)))
                    .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(30)).apiCallAttemptTimeout(Duration.ofSeconds(25)))
                    .build();
        }
        if (!ready) {
            try {
                client.headBucket(b -> b.bucket(bucket));
            } catch (S3Exception missing) {
                if (missing.statusCode() != 404) {
                    throw missing;
                }
                try {
                    client.createBucket(b -> b.bucket(bucket));
                } catch (S3Exception race) {
                    if (!"BucketAlreadyOwnedByYou".equals(race.awsErrorDetails().errorCode())) {
                        throw race;
                    }
                }
            }
            // S3 buckets are private by default. The local gateway requires credentials for every action.
            // Never install a public policy or return a presigned URL.
            ready = true;
        }
        return client;
    }

    @Override
    public void put(String key, byte[] content) {
        client().putObject(b -> b.bucket(bucket).key(key), RequestBody.fromBytes(content));
    }

    @Override
    public byte[] get(String key) {
        return client().getObjectAsBytes(b -> b.bucket(bucket).key(key)).asByteArray();
    }

    @Override
    public void delete(String key) {
        client().deleteObject(b -> b.bucket(bucket).key(key));
    }

    @Override
    public synchronized void close() {
        if (client != null) {
            client.close();
        }
    }
}
