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
@EnableConfigurationProperties(LocalStorageProperties.class)
class LocalStorageConfiguration {

    @Bean
    @Primary
    StorageProvider storageProvider(LocalStorageProperties properties) {
        return new LocalStorageProvider(properties);
    }

    @Bean("asoAttachmentStorage")
    @Profile("aso-synthetic & !aso-local")
    StorageProvider syntheticAsoStorage(@Qualifier("storageProvider") StorageProvider storage) {
        return storage;
    }

    @Bean("asoAttachmentStorage")
    @Profile("aso-local & !aso-synthetic")
    StorageProvider localAsoStorage(@Value("${security.aso.local-storage-directory}") String directory,
                                    LocalStorageProperties commonStorage) {
        Path path = Path.of(directory);
        if (!path.isAbsolute() || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                || path.normalize().equals(Path.of(commonStorage.basePath()).toAbsolutePath().normalize())) {
            throw new IllegalStateException("A separate private ASO storage directory is required");
        }
        return new LocalStorageProvider(new LocalStorageProperties(directory));
    }
}
