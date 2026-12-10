package com.renovar.canteiro.io.shared.infrastructure.storage;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

@Configuration
@EnableConfigurationProperties({LocalStorageProperties.class, ObjectStorageProperties.class})
class LocalStorageConfiguration {
    private static final String LOCAL = "local";
    private static final String OBJECT_STORAGE = "s3";

    /** Desenvolvimento usa disco local; produção usa object storage compatível com S3 ({@code storage.provider=s3}). */
    @Bean
    @Primary
    StorageProvider storageProvider(@Value("${storage.provider:local}") String provider, LocalStorageProperties properties,
                                    ObjectStorageProperties objectStorage) {
        return switch (provider) {
            case LOCAL -> new LocalStorageProvider(properties);
            case OBJECT_STORAGE -> ObjectStorageProvider.create(objectStorage, objectStorage.bucket());
            default -> throw new IllegalStateException("Use storage.provider=local ou storage.provider=s3.");
        };
    }

    @Bean("asoAttachmentStorage")
    @Profile("aso-synthetic & !aso-local")
    StorageProvider syntheticAsoStorage(@Qualifier("storageProvider") StorageProvider storage) {
        return storage;
    }

    @Bean("asoAttachmentStorage")
    @Profile("aso-local & !aso-synthetic")
    StorageProvider localAsoStorage(@Value("${security.aso.local-storage-directory}") String directory,
                                    LocalStorageProperties commonStorage,
                                    @Value("${storage.provider:local}") String provider,
                                    @Value("${security.aso.s3-bucket:}") String asoBucket,
                                    ObjectStorageProperties objectStorage) {
        if (OBJECT_STORAGE.equals(provider)) {
            // ASO tem dado de saúde: fica num bucket próprio, separado dos demais anexos.
            if (asoBucket.isBlank() || asoBucket.equals(objectStorage.bucket())) {
                throw new IllegalStateException("Configure um bucket privado separado para os ASOs.");
            }
            return ObjectStorageProvider.create(objectStorage, asoBucket);
        }
        Path path = Path.of(directory);
        if (!path.isAbsolute() || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                || path.normalize().equals(Path.of(commonStorage.basePath()).toAbsolutePath().normalize())) {
            throw new IllegalStateException("Configure uma pasta privada separada para os ASOs.");
        }
        return new LocalStorageProvider(new LocalStorageProperties(directory));
    }
}
