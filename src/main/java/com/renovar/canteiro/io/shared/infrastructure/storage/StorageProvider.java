package com.renovar.canteiro.io.shared.infrastructure.storage;

public interface StorageProvider {

    void store(String storageKey, byte[] content);

    byte[] load(String storageKey);

    default java.io.InputStream openStream(String storageKey) {
        return new java.io.ByteArrayInputStream(load(storageKey));
    }

    void delete(String storageKey);

    /**
     * Apaga todos os arquivos sob a pasta {@code prefix} e devolve quantos saíram.
     * Usado só na exclusão dos dados de empresa encerrada; o prefixo precisa nomear uma pasta da empresa.
     */
    default int deleteByPrefix(String prefix) {
        throw new UnsupportedOperationException("Este armazenamento não apaga por pasta.");
    }

    /** Pasta terminada no ID da empresa (ex.: {@code companies/<uuid>/}), sem caminho relativo ou absoluto. */
    static String requireCompanyFolder(String prefix) {
        if (prefix == null || !COMPANY_FOLDER.matcher(prefix).matches()) {
            throw new IllegalArgumentException("Informe a pasta de uma empresa, como companies/{id}/.");
        }
        return prefix;
    }

    java.util.regex.Pattern COMPANY_FOLDER = java.util.regex.Pattern.compile(
            "([a-z][a-z-]*/)*[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/");
}
