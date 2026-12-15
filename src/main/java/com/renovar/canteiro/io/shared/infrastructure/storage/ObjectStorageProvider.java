package com.renovar.canteiro.io.shared.infrastructure.storage;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.io.InputStream;
import java.net.URI;
import java.util.regex.Pattern;

/**
 * Grava os anexos em object storage compatível com S3. Os arquivos continuam privados: o bucket não deve
 * ter acesso público e o download sempre passa pela API autenticada. Mensagens do provedor não vazam.
 */
final class ObjectStorageProvider implements StorageProvider {
    private static final Pattern UNSAFE_SEGMENT = Pattern.compile("(^|/)\\.{1,2}(/|$)");

    private final S3Client client;
    private final String bucket;

    ObjectStorageProvider(S3Client client, String bucket) {
        if (bucket == null || bucket.isBlank()) {
            throw new IllegalStateException("Configure o bucket do armazenamento de arquivos.");
        }
        this.client = client;
        this.bucket = bucket;
    }

    static ObjectStorageProvider create(ObjectStorageProperties properties, String bucket) {
        if (properties.region() == null || properties.region().isBlank()) {
            throw new IllegalStateException("Configure a região do armazenamento de arquivos.");
        }
        var builder = S3Client.builder()
                .httpClient(UrlConnectionHttpClient.create())
                .region(Region.of(properties.region()))
                .credentialsProvider(credentials(properties))
                .forcePathStyle(properties.pathStyle())
                // Provedores compatíveis com S3 nem sempre aceitam os checksums opcionais mais novos.
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED);
        if (properties.endpoint() != null && !properties.endpoint().isBlank()) {
            builder.endpointOverride(URI.create(properties.endpoint()));
        }
        return new ObjectStorageProvider(builder.build(), bucket);
    }

    private static AwsCredentialsProvider credentials(ObjectStorageProperties properties) {
        boolean hasAccess = properties.accessKey() != null && !properties.accessKey().isBlank();
        boolean hasSecret = properties.secretKey() != null && !properties.secretKey().isBlank();
        if (hasAccess != hasSecret) {
            throw new IllegalStateException("Configure a chave de acesso e a chave secreta do armazenamento juntas.");
        }
        return hasAccess
                ? StaticCredentialsProvider.create(AwsBasicCredentials.create(properties.accessKey(), properties.secretKey()))
                : DefaultCredentialsProvider.builder().build();
    }

    @Override
    public void store(String storageKey, byte[] content) {
        String key = key(storageKey);
        try {
            client.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentLength((long) content.length).build(),
                    RequestBody.fromBytes(content));
        } catch (SdkException exception) {
            throw new IllegalStateException("Não foi possível salvar o anexo.", exception);
        }
    }

    @Override
    public byte[] load(String storageKey) {
        String key = key(storageKey);
        try {
            return client.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket).key(key).build()).asByteArray();
        } catch (SdkException exception) {
            throw new IllegalStateException("Não foi possível carregar o anexo.", exception);
        }
    }

    @Override
    public InputStream openStream(String storageKey) {
        String key = key(storageKey);
        try {
            return client.getObject(GetObjectRequest.builder().bucket(bucket).key(key).build());
        } catch (SdkException exception) {
            throw new IllegalStateException("Não foi possível abrir o anexo.", exception);
        }
    }

    @Override
    public void delete(String storageKey) {
        String key = key(storageKey);
        try {
            client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
        } catch (SdkException exception) {
            throw new IllegalStateException("Não foi possível apagar o anexo.", exception);
        }
    }

    @Override
    public int deleteByPrefix(String prefix) {
        String folder = key(StorageProvider.requireCompanyFolder(prefix));
        int deleted = 0;
        try {
            // Lotes de até 1.000 chaves, o limite do DeleteObjects; a listagem segue as páginas.
            for (var page : client.listObjectsV2Paginator(ListObjectsV2Request.builder().bucket(bucket).prefix(folder).build())) {
                var ids = page.contents().stream().map(S3Object::key)
                        .map(k -> ObjectIdentifier.builder().key(k).build()).toList();
                if (ids.isEmpty()) continue;
                var result = client.deleteObjects(DeleteObjectsRequest.builder().bucket(bucket)
                        .delete(Delete.builder().objects(ids).quiet(true).build()).build());
                if (result.hasErrors() && !result.errors().isEmpty()) {
                    throw new IllegalStateException("O armazenamento recusou apagar " + result.errors().size() + " arquivo(s) da empresa.");
                }
                deleted += ids.size();
            }
            return deleted;
        } catch (SdkException exception) {
            throw new IllegalStateException("Não foi possível apagar os arquivos da empresa.", exception);
        }
    }

    /** Mesma proteção do disco local: a chave nunca sai do espaço da aplicação. */
    private static String key(String storageKey) {
        if (storageKey == null || storageKey.isBlank() || storageKey.startsWith("/") || storageKey.contains("\\")
                || UNSAFE_SEGMENT.matcher(storageKey).find()) {
            throw new IllegalArgumentException("O arquivo está fora da pasta de armazenamento.");
        }
        return storageKey;
    }
}
