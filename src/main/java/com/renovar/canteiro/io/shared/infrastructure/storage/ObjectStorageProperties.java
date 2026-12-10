package com.renovar.canteiro.io.shared.infrastructure.storage;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Object storage compatível com S3 (AWS S3, Cloudflare R2, Backblaze B2, MinIO).
 * Sem endpoint, usa o endpoint padrão da AWS para a região. Sem chaves, usa a cadeia padrão de credenciais.
 */
@ConfigurationProperties(prefix = "storage.s3")
public record ObjectStorageProperties(String endpoint, String region, String bucket, String accessKey,
                                      String secretKey, boolean pathStyle) {
}
