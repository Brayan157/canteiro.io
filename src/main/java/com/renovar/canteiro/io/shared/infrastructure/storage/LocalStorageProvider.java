package com.renovar.canteiro.io.shared.infrastructure.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

final class LocalStorageProvider implements StorageProvider {

    private final Path basePath;

    LocalStorageProvider(LocalStorageProperties properties) {
        if (properties.basePath() == null || properties.basePath().isBlank()) {
            throw new IllegalArgumentException("Configure a pasta base do armazenamento local.");
        }
        this.basePath = Path.of(properties.basePath()).toAbsolutePath().normalize();
    }

    @Override
    public void store(String storageKey, byte[] content) {
        Path target = resolve(storageKey);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, content);
        } catch (IOException exception) {
            throw new IllegalStateException("Não foi possível salvar o anexo.", exception);
        }
    }

    @Override
    public byte[] load(String storageKey) {
        try {
            return Files.readAllBytes(resolve(storageKey));
        } catch (IOException exception) {
            throw new IllegalStateException("Não foi possível carregar o anexo.", exception);
        }
    }

    @Override
    public void delete(String storageKey) {
        try {
            Files.deleteIfExists(resolve(storageKey));
        } catch (IOException exception) {
            throw new IllegalStateException("Não foi possível apagar o anexo.", exception);
        }
    }

    @Override
    public java.io.InputStream openStream(String storageKey) {
        try { return Files.newInputStream(resolve(storageKey)); }
        catch (IOException exception) { throw new IllegalStateException("Não foi possível abrir o anexo.", exception); }
    }

    private Path resolve(String storageKey) {
        Path target = basePath.resolve(storageKey).normalize();
        if (!target.startsWith(basePath)) {
            throw new IllegalArgumentException("O arquivo está fora da pasta de armazenamento.");
        }
        return target;
    }
}
