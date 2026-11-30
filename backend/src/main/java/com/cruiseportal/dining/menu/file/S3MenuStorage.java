package com.cruiseportal.dining.menu.file;

import java.net.URI;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.S3Exception;

@Component
class S3MenuStorage implements MenuStorage, AutoCloseable {
    private final String endpoint;
    private final Region region;
    private final String key;
    private final String secret;
    private final String bucket;
    private S3Client client;
    private AwsCredentialsProvider credentials;
    private boolean ready;

    /**
     * An empty endpoint uses the standard AWS S3 endpoint of the region.
     * Empty access and secret keys use the default AWS credential chain, including the cloud menu profile (F-10 contract, Decision 6a).
     */
    S3MenuStorage(@Value("${dining.files.endpoint:}") String endpoint, @Value("${dining.files.region:us-east-1}") String region,
            @Value("${dining.files.access-key:}") String key, @Value("${dining.files.secret-key:}") String secret,
            @Value("${dining.files.bucket:cruise-menu-files}") String bucket) {
        if (region.isBlank()) {
            throw new IllegalStateException("Menu storage region is unavailable.");
        }
        if (key.isBlank() != secret.isBlank()) {
            throw new IllegalStateException("Menu storage credentials are incomplete.");
        }
        this.endpoint = endpoint;
        this.region = Region.of(region);
        this.key = key;
        this.secret = secret;
        this.bucket = bucket;
    }

    @EventListener(ApplicationReadyEvent.class)
    void startup() {
        // Prepare the local gateway bucket early. AWS S3 connects at the first file operation.
        if (usesGateway()) {
            try {
                client();
            } catch (RuntimeException unavailable) {
                // Storage can start after the backend. The next operation retries initialization.
            }
        }
    }

    private synchronized S3Client client() {
        if (client == null) {
            credentials = credentials();
            var builder = S3Client.builder().region(region).credentialsProvider(credentials)
                    // Use fixed-length signed requests. Optional AWS checksum trailers are not portable to S3 gateways.
                    .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                    // The local S3 gateway needs path-style addresses. AWS S3 uses its standard addresses.
                    .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(usesGateway()).chunkedEncodingEnabled(false).build())
                    .httpClientBuilder(UrlConnectionHttpClient.builder()
                            .connectionTimeout(Duration.ofSeconds(5)).socketTimeout(Duration.ofSeconds(20)))
                    .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(30)).apiCallAttemptTimeout(Duration.ofSeconds(25)));
            if (usesGateway()) {
                builder.endpointOverride(URI.create(endpoint));
            }
            client = builder.build();
        }
        if (!ready) {
            try {
                client.headBucket(b -> b.bucket(bucket));
            } catch (S3Exception missing) {
                // Only the local gateway creates its bucket. Terraform creates the AWS S3 bucket.
                if (missing.statusCode() != 404 || !usesGateway()) {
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

    private boolean usesGateway() {
        return !endpoint.isBlank();
    }

    private AwsCredentialsProvider credentials() {
        if (key.isBlank()) {
            return DefaultCredentialsProvider.builder().build();
        }
        return StaticCredentialsProvider.create(AwsBasicCredentials.create(key, secret));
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
        if (credentials instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception ignored) {
                // Closing the credentials provider releases only local resources.
            }
        }
    }
}
