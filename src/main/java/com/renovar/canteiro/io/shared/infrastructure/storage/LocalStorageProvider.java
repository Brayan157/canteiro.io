package com.renovar.canteiro.io.shared.infrastructure.storage;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Comparator;
import java.util.List;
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
    public int deleteByPrefix(String prefix) {
        Path folder = resolve(StorageProvider.requireCompanyFolder(prefix));
        if (!Files.isDirectory(folder, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return 0;
        try (var walk = Files.walk(folder)) {
            List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
            int files = 0;
            for (Path path : paths) {
                if (Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) files++;
                Files.delete(path);
            }
            return files;
        } catch (IOException | UncheckedIOException exception) {
            throw new IllegalStateException("Não foi possível apagar os arquivos da empresa.", exception);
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
