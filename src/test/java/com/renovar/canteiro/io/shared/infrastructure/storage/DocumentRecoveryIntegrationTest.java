package com.renovar.canteiro.io.shared.infrastructure.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DocumentRecoveryIntegrationTest {
    @Test
    void verifiesEveryObjectBeforeRestoringIntoAnotherBucket(@TempDir Path generation) throws Exception {
        try (var server = new GenericContainer<>("adobe/s3mock:5.2.3")
                .withEnv("JAVA_TOOL_OPTIONS", "-XX:TieredStopAtLevel=1 -XX:ActiveProcessorCount=2")
                .withExposedPorts(9090).withStartupTimeout(Duration.ofMinutes(5))) {
            server.start();
            try (var client = S3Client.builder().endpointOverride(URI.create("http://" + server.getHost()
                    + ":" + server.getMappedPort(9090))).region(Region.US_EAST_1).forcePathStyle(true)
                    .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
                    .build()) {
                client.createBucket(request -> request.bucket("source"));
                client.createBucket(request -> request.bucket("recovered"));
                var source = new ObjectStorageProvider(client, "source");
                var recovered = new ObjectStorageProvider(client, "recovered");
                var manifest = new LinkedHashMap<String, String>();
                for (String area : List.of("aso", "contracts", "exams", "certificates", "attachments")) {
                    String key = area + "/synthetic.bin";
                    byte[] bytes = new byte[4096];
                    new java.security.SecureRandom().nextBytes(bytes);
                    source.store(key, bytes);
                    manifest.put(key, digest(bytes));
                }
                for (String key : manifest.keySet()) {
                    try (var stream = source.openStream(key)) {
                        Files.copy(stream, generation.resolve(manifest.get(key)));
                    }
                    source.delete(key);
                }
                String first = manifest.values().iterator().next();
                Path saved = generation.resolve(first);
                byte[] intact = Files.readAllBytes(saved);
                Files.write(saved, new byte[]{0});
                assertThatThrownBy(() -> verified(saved, first)).isInstanceOf(IllegalStateException.class);
                Files.delete(saved);
                assertThatThrownBy(() -> verified(saved, first)).isInstanceOf(java.io.IOException.class);
                Files.write(saved, intact);
                for (var entry : manifest.entrySet()) {
                    String hash = entry.getValue();
                    recovered.store(entry.getKey(), verified(generation.resolve(hash), hash));
                    assertThat(digest(recovered.load(entry.getKey()))).isEqualTo(hash);
                }
            }
        }
    }

    private static byte[] verified(Path file, String hash) throws Exception {
        byte[] content = Files.readAllBytes(file);
        if (!digest(content).equals(hash)) {
            throw new IllegalStateException("Invalid document");
        }
        return content;
    }

    private static String digest(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }
}
