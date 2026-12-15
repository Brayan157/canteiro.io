package com.renovar.canteiro.io.shared.infrastructure.storage;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
class ObjectStorageProviderIntegrationTest {
    private static final String BUCKET = "canteiro-anexos";

    private static final String ACCESS_KEY = "teste";
    private static final String SECRET_KEY = "teste-secreto";

    @Container
    static final GenericContainer<?> S3 = new GenericContainer<>("adobe/s3mock:5.2.3")
            .withExposedPorts(9090).waitingFor(Wait.forListeningPort().withStartupTimeout(java.time.Duration.ofMinutes(3)));

    private static ObjectStorageProperties properties;

    private static String endpoint() {
        return "http://" + S3.getHost() + ":" + S3.getMappedPort(9090);
    }

    @BeforeAll
    static void createBucket() {
        properties = new ObjectStorageProperties(endpoint(), "us-east-1", BUCKET, ACCESS_KEY,
                SECRET_KEY, true);
        try (var admin = S3Client.builder().endpointOverride(URI.create(endpoint())).region(Region.US_EAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(ACCESS_KEY, SECRET_KEY)))
                .forcePathStyle(true).build()) {
            admin.createBucket(request -> request.bucket(BUCKET));
        }
    }

    @Test
    void gravaLeAbreEApagaOArquivoPelaMesmaChave() throws Exception {
        var storage = ObjectStorageProvider.create(properties, BUCKET);
        String key = "empresa-1/contratos/contrato-1/documento.pdf";
        byte[] content = "%PDF-1.4 contrato".getBytes(StandardCharsets.US_ASCII);

        storage.store(key, content);

        assertThat(storage.load(key)).isEqualTo(content);
        try (InputStream stream = storage.openStream(key)) {
            assertThat(stream.readAllBytes()).isEqualTo(content);
        }
        storage.delete(key);
        assertThatThrownBy(() -> storage.load(key)).isInstanceOf(IllegalStateException.class)
                .hasMessage("Não foi possível carregar o anexo.");
    }

    @Test
    void apagaSoAPastaDaEmpresaInclusiveAlemDeUmaPaginaDaListagem() {
        var storage = ObjectStorageProvider.create(properties, BUCKET);
        String company = java.util.UUID.randomUUID().toString();
        String other = java.util.UUID.randomUUID().toString();
        byte[] content = "x".getBytes(StandardCharsets.US_ASCII);
        for (int i = 0; i < 1005; i++) storage.store("invoices/" + company + "/nf-" + i + ".pdf", content);
        storage.store("invoices/" + other + "/nf.pdf", content);
        storage.store("invoices/" + company + "-vizinha/nf.pdf", content);

        assertThat(storage.deleteByPrefix("invoices/" + company + "/")).isEqualTo(1005);

        assertThatThrownBy(() -> storage.load("invoices/" + company + "/nf-0.pdf")).isInstanceOf(IllegalStateException.class);
        assertThat(storage.load("invoices/" + other + "/nf.pdf")).isEqualTo(content);
        assertThat(storage.load("invoices/" + company + "-vizinha/nf.pdf")).isEqualTo(content);
        assertThat(storage.deleteByPrefix("invoices/" + company + "/")).isZero();
        assertThatThrownBy(() -> storage.deleteByPrefix("invoices/")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void arquivoAusenteNaoVazaMensagemDoProvedor() {
        var storage = ObjectStorageProvider.create(properties, BUCKET);

        assertThatThrownBy(() -> storage.load("empresa-1/inexistente.pdf")).isInstanceOf(IllegalStateException.class)
                .hasMessage("Não foi possível carregar o anexo.");
        assertThatThrownBy(() -> storage.openStream("empresa-1/inexistente.pdf")).isInstanceOf(IllegalStateException.class)
                .hasMessage("Não foi possível abrir o anexo.");
    }

    @Test
    void recusaChaveQueSaiDoEspacoDaAplicacao() {
        var storage = ObjectStorageProvider.create(properties, BUCKET);
        byte[] content = {1};

        for (String key : new String[]{"../outra-empresa/a.pdf", "empresa-1/../../a.pdf", "/raiz.pdf", "empresa\\a.pdf", " ", "a/./b"}) {
            assertThatThrownBy(() -> storage.store(key, content)).as(key).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void exigeBucketRegiaoECredenciaisCompletas() {
        assertThatThrownBy(() -> ObjectStorageProvider.create(properties, " ")).isInstanceOf(IllegalStateException.class)
                .hasMessage("Configure o bucket do armazenamento de arquivos.");
        var semRegiao = new ObjectStorageProperties(endpoint(), "", BUCKET, "a", "b", true);
        assertThatThrownBy(() -> ObjectStorageProvider.create(semRegiao, BUCKET)).isInstanceOf(IllegalStateException.class)
                .hasMessage("Configure a região do armazenamento de arquivos.");
        var meiaCredencial = new ObjectStorageProperties(endpoint(), "us-east-1", BUCKET, "a", "", true);
        assertThatThrownBy(() -> ObjectStorageProvider.create(meiaCredencial, BUCKET)).isInstanceOf(IllegalStateException.class)
                .hasMessage("Configure a chave de acesso e a chave secreta do armazenamento juntas.");
    }
}
