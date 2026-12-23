package com.renovar.canteiro.io.ppe.application;

import com.renovar.canteiro.io.employees.domain.AsoAttachmentScanner;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.shared.infrastructure.storage.PrivateAttachmentCipher;
import com.renovar.canteiro.io.shared.infrastructure.storage.StorageProvider;
import lombok.RequiredArgsConstructor;
import org.apache.pdfbox.Loader;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

/** Fotos e assinaturas do módulo: confere o conteúdo, guarda em pasta privada da empresa e valida ao ler. */
@Component
@RequiredArgsConstructor
class PpeFiles {
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final int MAX_DRAWING_BYTES = 512 * 1024;
    private static final int MAX_SIDE = 6000;
    private static final int MAX_PIXELS = 16_000_000;
    private static final int MAX_PDF_PAGES = 20;
    /** Menos que isto é um toque sem querer, não uma assinatura. */
    private static final int MIN_INK_PIXELS = 60;

    private final StorageProvider storage;
    private final ObjectProvider<PrivateAttachmentCipher> cipher;
    private final ObjectProvider<AsoAttachmentScanner> scanner;

    record Content(byte[] bytes, String contentType) {
        String sha256() { return digest(bytes); }
    }

    static Content photo(InputStream stream) throws IOException {
        return image(read(stream, MAX_BYTES, "8 MB"));
    }

    static Content drawing(InputStream stream) throws IOException {
        byte[] bytes = read(stream, MAX_DRAWING_BYTES, "512 KB");
        var content = image(bytes);
        if (!"image/png".equals(content.contentType())) throw PpeAccess.invalid("A assinatura na tela precisa ser um desenho em PNG.");
        if (inkPixels(ImageIO.read(new ByteArrayInputStream(bytes))) < MIN_INK_PIXELS) {
            throw PpeAccess.invalid("A assinatura está em branco. Peça para a pessoa assinar de novo.");
        }
        return content;
    }

    Content paper(InputStream stream) throws IOException {
        byte[] bytes = read(stream, MAX_BYTES, "8 MB");
        var content = isPdf(bytes) ? pdf(bytes) : image(bytes);
        var inspector = scanner.getIfAvailable();
        if (inspector != null) {
            switch (inspector.scan(bytes)) {
                case DETECTED -> throw PpeAccess.invalid("O arquivo não passou na verificação de segurança.");
                case INCONCLUSIVE -> throw unavailable("Não foi possível verificar o arquivo agora. Tente de novo em alguns minutos.");
                case CLEAN -> { }
            }
        }
        return content;
    }

    /** Guarda o arquivo e o apaga se a transação não for gravada. Devolve se ficou cifrado. */
    boolean store(String key, Content content, boolean sensitive) {
        var encryption = sensitive ? cipher.getIfAvailable() : null;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) storage.delete(key);
            }
        });
        try {
            storage.store(key, encryption == null ? content.bytes() : encryption.encrypt(key, content.bytes()));
        } catch (IllegalStateException failure) {
            throw unavailable("Não foi possível guardar o arquivo agora. Tente de novo.");
        }
        return encryption != null;
    }

    byte[] load(String key, int size, String sha256, boolean encrypted) {
        byte[] bytes;
        try {
            bytes = storage.load(key);
            if (encrypted) {
                var encryption = cipher.getIfAvailable();
                if (encryption == null) throw new IllegalStateException("A chave dos anexos não está configurada.");
                bytes = encryption.decrypt(key, size, bytes);
            }
        } catch (RuntimeException failure) {
            throw unavailable("Não foi possível abrir o arquivo agora. Tente de novo.");
        }
        if (bytes.length != size || !digest(bytes).equals(sha256)) throw new IllegalStateException("O arquivo de EPI foi alterado e não passou na conferência.");
        return bytes;
    }

    /** Some só depois que a troca foi gravada. */
    void deleteAfterCommit(String key) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() { storage.delete(key); }
        });
    }

    static String signatureKey(UUID company, UUID handover, UUID signature) {
        return "companies/" + company + "/ppe/handovers/" + handover + "/signatures/" + signature;
    }

    static String photoKey(UUID company, UUID item, UUID photo) {
        return "companies/" + company + "/ppe/items/" + item + "/photos/" + photo;
    }

    private static byte[] read(InputStream stream, int limit, String label) throws IOException {
        byte[] bytes = stream.readNBytes(limit + 1);
        if (bytes.length > limit) {
            throw new ApiException(HttpStatus.valueOf(413), ErrorCode.BUSINESS_RULE_VIOLATION, "O arquivo passa do limite de " + label + ".");
        }
        return bytes;
    }

    private static Content image(byte[] bytes) {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw invalidFile();
            var reader = readers.next();
            try {
                String type = switch (reader.getFormatName().toLowerCase(Locale.ROOT)) {
                    case "jpeg" -> "image/jpeg";
                    case "png" -> "image/png";
                    default -> throw invalidFile();
                };
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || width > MAX_SIDE || height > MAX_SIDE || (long) width * height > MAX_PIXELS) {
                    throw PpeAccess.invalid("A imagem é grande demais.");
                }
                if (reader.read(0) == null) throw invalidFile();
                return new Content(bytes, type);
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException failure) {
            throw invalidFile();
        }
    }

    private static Content pdf(byte[] bytes) {
        try (var document = Loader.loadPDF(bytes)) {
            if (document.isEncrypted() || document.getNumberOfPages() < 1 || document.getNumberOfPages() > MAX_PDF_PAGES) throw invalidFile();
            return new Content(bytes, "application/pdf");
        } catch (IOException failure) {
            throw invalidFile();
        }
    }

    private static boolean isPdf(byte[] bytes) {
        return bytes.length > 5 && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F' && bytes[4] == '-';
    }

    private static int inkPixels(BufferedImage image) {
        int ink = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int pixel = image.getRGB(x, y);
                int light = ((pixel >> 16 & 255) + (pixel >> 8 & 255) + (pixel & 255)) / 3;
                if ((pixel >>> 24) > 100 && light < 150 && ++ink >= MIN_INK_PIXELS) return ink;
            }
        }
        return ink;
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 não está disponível.", impossible);
        }
    }

    private static ApiException invalidFile() {
        return PpeAccess.invalid("Envie uma foto JPEG ou PNG, ou um PDF sem senha com até " + MAX_PDF_PAGES + " páginas.");
    }

    private static ApiException unavailable(String message) {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.BUSINESS_RULE_VIOLATION, message);
    }
}
