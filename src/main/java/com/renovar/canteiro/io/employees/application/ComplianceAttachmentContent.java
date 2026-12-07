package com.renovar.canteiro.io.employees.application;

import com.renovar.canteiro.io.employees.domain.EmployeeComplianceAttachment.Kind;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import org.apache.pdfbox.Loader;
import org.springframework.http.HttpStatus;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

record ComplianceAttachmentContent(byte[] bytes, String contentType) {
    private static final int PDF_LIMIT = 10 * 1024 * 1024;
    private static final int IMAGE_LIMIT = 8 * 1024 * 1024;

    static ComplianceAttachmentContent read(InputStream stream, Kind kind) {
        try {
            byte[] bytes = stream.readNBytes(PDF_LIMIT + 1);
            if (bytes.length > PDF_LIMIT) {
                throw tooLarge();
            }
            if (bytes.length >= 5 && "%PDF-".equals(new String(bytes, 0, 5, StandardCharsets.US_ASCII))) {
                try (var pdf = Loader.loadPDF(bytes)) {
                    if (pdf.isEncrypted() || pdf.getNumberOfPages() < 1 || pdf.getNumberOfPages() > 10) {
                        throw invalid(kind);
                    }
                }
                return new ComplianceAttachmentContent(bytes, "application/pdf");
            }
            if (kind != Kind.ASO) {
                throw invalid(kind);
            }
            return normalizeImage(bytes);
        } catch (IOException | IllegalArgumentException exception) {
            throw invalid(kind);
        }
    }

    private static ComplianceAttachmentContent normalizeImage(byte[] bytes) throws IOException {
        if (bytes.length > IMAGE_LIMIT) {
            throw tooLarge();
        }
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw invalid(Kind.ASO);
            }
            var reader = readers.next();
            try {
                String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                if (!"jpeg".equals(format) && !"png".equals(format)) {
                    throw invalid(Kind.ASO);
                }
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width < 1 || height < 1 || width > 6000 || height > 6000 || (long) width * height > 16_000_000) {
                    throw invalid(Kind.ASO);
                }
                var result = new ByteArrayOutputStream();
                try (var output = new MemoryCacheImageOutputStream(result)) {
                    if (!ImageIO.write(reader.read(0), format, output)) {
                        throw invalid(Kind.ASO);
                    }
                }
                if (result.size() > IMAGE_LIMIT) {
                    throw tooLarge();
                }
                return new ComplianceAttachmentContent(result.toByteArray(), "image/" + format);
            } finally {
                reader.dispose();
            }
        }
    }

    private static ApiException invalid(Kind kind) {
        String detail = switch (kind) {
            case ASO -> "A valid PDF, JPEG or PNG is required within the supported document or image dimensions";
            case CERTIFICATE -> "A valid PDF certificate of up to ten pages is required";
            case OCCUPATIONAL_EXAM -> "A valid PDF of up to ten pages is required";
        };
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BUSINESS_RULE_VIOLATION, detail);
    }

    private static ApiException tooLarge() {
        return new ApiException(HttpStatus.CONTENT_TOO_LARGE, ErrorCode.BUSINESS_RULE_VIOLATION,
                "Attachment exceeds the supported file size");
    }
}
