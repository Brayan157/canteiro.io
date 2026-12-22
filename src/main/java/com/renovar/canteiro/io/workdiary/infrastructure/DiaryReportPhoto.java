package com.renovar.canteiro.io.workdiary.infrastructure;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Prepara a foto para o PDF: tamanho menor e em pé, seguindo a orientação gravada pela câmera. */
final class DiaryReportPhoto {
    private static final int MAX_SIDE = 1000;
    private static final int ORIENTATION_TAG = 0x0112;

    private DiaryReportPhoto() {
    }

    static BufferedImage read(byte[] bytes) throws IOException {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new IOException("Formato de foto não reconhecido");
            }
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int step = Math.max(1, Math.max(reader.getWidth(0), reader.getHeight(0)) / (2 * MAX_SIDE));
                var options = reader.getDefaultReadParam();
                options.setSourceSubsampling(step, step, 0, 0);
                return upright(reader.read(0, options), orientation(bytes));
            } finally {
                reader.dispose();
            }
        }
    }

    private static BufferedImage upright(BufferedImage source, int orientation) {
        double scale = Math.min(1, (double) MAX_SIDE / Math.max(source.getWidth(), source.getHeight()));
        int width = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(source.getHeight() * scale));
        boolean sideways = orientation >= 5;
        var target = new BufferedImage(sideways ? height : width, sideways ? width : height, BufferedImage.TYPE_INT_RGB);
        var graphics = target.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, target.getWidth(), target.getHeight());
            graphics.transform(switch (orientation) {
                case 2 -> new AffineTransform(-1, 0, 0, 1, width, 0);
                case 3 -> new AffineTransform(-1, 0, 0, -1, width, height);
                case 4 -> new AffineTransform(1, 0, 0, -1, 0, height);
                case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
                case 6 -> new AffineTransform(0, 1, -1, 0, height, 0);
                case 7 -> new AffineTransform(0, -1, -1, 0, height, width);
                case 8 -> new AffineTransform(0, -1, 1, 0, 0, width);
                default -> new AffineTransform();
            });
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        return target;
    }

    /** Lê só a orientação EXIF do JPEG. Qualquer estrutura inesperada vale como foto em pé. */
    static int orientation(byte[] bytes) {
        try {
            var data = ByteBuffer.wrap(bytes);
            if (data.getShort(0) != (short) 0xFFD8) {
                return 1;
            }
            int position = 2;
            while ((data.get(position) & 0xFF) == 0xFF) {
                int marker = data.get(position + 1) & 0xFF;
                if (marker == 0xDA) {
                    return 1;
                }
                if (marker == 0xE1 && data.getInt(position + 4) == 0x45786966) {
                    return tiffOrientation(data, position + 10);
                }
                position += 2 + (data.getShort(position + 2) & 0xFFFF);
            }
            return 1;
        } catch (IndexOutOfBoundsException malformed) {
            return 1;
        }
    }

    private static int tiffOrientation(ByteBuffer data, int tiff) {
        data.order(data.getShort(tiff) == 0x4949 ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
        int directory = tiff + data.getInt(tiff + 4);
        int entries = data.getShort(directory) & 0xFFFF;
        for (int index = 0; index < entries; index++) {
            int entry = directory + 2 + index * 12;
            if ((data.getShort(entry) & 0xFFFF) == ORIENTATION_TAG) {
                int value = data.getShort(entry + 8);
                return value >= 1 && value <= 8 ? value : 1;
            }
        }
        return 1;
    }
}
