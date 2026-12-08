package com.smartdocs.invoice.service;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

@Service
public class DocumentTextExtractionService {

    public static class ExtractionOutcome {
        private final boolean success;
        private final String extractedText;
        private final String extractionSource;
        private final int pageCount;
        private final String errorMessage;

        private ExtractionOutcome(boolean success, String extractedText, String extractionSource, int pageCount, String errorMessage) {
            this.success = success;
            this.extractedText = extractedText;
            this.extractionSource = extractionSource;
            this.pageCount = pageCount;
            this.errorMessage = errorMessage;
        }

        public static ExtractionOutcome ok(String text, String source, int pageCount) {
            return new ExtractionOutcome(true, text, source, pageCount, null);
        }

        public static ExtractionOutcome fail(String errorMessage) {
            return new ExtractionOutcome(false, null, null, 0, errorMessage);
        }

        public boolean isSuccess() { return success; }
        public String getExtractedText() { return extractedText; }
        public String getExtractionSource() { return extractionSource; }
        public int getPageCount() { return pageCount; }
        public String getErrorMessage() { return errorMessage; }
    }

    private static final int MIN_DIGITAL_CHARS_PER_PAGE = 15;

    private final String tesseractExecutable;
    private final String ocrLanguage;
    private final int timeoutSeconds;

    public DocumentTextExtractionService(
            @Value("${app.ocr.tesseract-path:tesseract}") String tesseractExecutable,
            @Value("${app.ocr.language:eng}") String ocrLanguage,
            @Value("${app.ocr.timeout-seconds:30}") int timeoutSeconds
    ) {
        this.tesseractExecutable = tesseractExecutable;
        this.ocrLanguage = ocrLanguage;
        this.timeoutSeconds = Math.max(timeoutSeconds, 5);
    }

    public ExtractionOutcome extractText(Path filePath, String originalFilename) {
        if (filePath == null || !Files.exists(filePath)) {
            return ExtractionOutcome.fail("Stored invoice file could not be located on disk.");
        }
        try {
            if (Files.size(filePath) <= 0) {
                return ExtractionOutcome.fail("Document is empty (0 bytes) and contains no readable text.");
            }
        } catch (IOException e) {
            return ExtractionOutcome.fail("Unable to read invoice file metadata.");
        }

        String ext = getExtension(originalFilename != null ? originalFilename : filePath.getFileName().toString());
        if ("pdf".equals(ext)) {
            return extractFromPdf(filePath);
        } else if ("png".equals(ext) || "jpg".equals(ext) || "jpeg".equals(ext)) {
            return extractFromImage(filePath);
        } else {
            return ExtractionOutcome.fail("Unsupported document format for text extraction.");
        }
    }

    private ExtractionOutcome extractFromPdf(Path pdfPath) {
        try (PDDocument document = Loader.loadPDF(pdfPath.toFile())) {
            if (document.isEncrypted()) {
                return ExtractionOutcome.fail("PDF is password-protected or encrypted and cannot be read automatically.");
            }
            int totalPages = document.getNumberOfPages();
            if (totalPages <= 0) {
                return ExtractionOutcome.fail("PDF contains zero pages.");
            }

            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            PDFRenderer renderer = null;

            StringBuilder combined = new StringBuilder();
            boolean usedDigital = false;
            boolean usedOcr = false;

            for (int page = 1; page <= totalPages; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String pageText = normalizeWhitespace(stripper.getText(document));

                String pageSource;
                if (hasUsableText(pageText, MIN_DIGITAL_CHARS_PER_PAGE)) {
                    pageSource = "PDF_TEXT";
                    usedDigital = true;
                } else {
                    if (renderer == null) {
                        renderer = new PDFRenderer(document);
                    }
                    BufferedImage pageImage = renderer.renderImageWithDPI(page - 1, 300f, ImageType.RGB);
                    Path tempImg = Files.createTempFile("smartdocs-pdf-page-", ".png");
                    try {
                        ImageIO.write(pageImage, "png", tempImg.toFile());
                        String ocrText = extractReadableImageText(pageImage, tempImg);
                        pageText = normalizeWhitespace(ocrText);
                    } finally {
                        Files.deleteIfExists(tempImg);
                    }
                    pageSource = "TESSERACT_OCR";
                    usedOcr = true;
                }

                if (combined.length() > 0) {
                    combined.append("\n\n");
                }
                combined.append("=== [Page ").append(page).append(" of ").append(totalPages)
                        .append(" | Source: ").append(pageSource).append("] ===\n");
                combined.append(pageText);
            }

            String finalText = combined.toString().trim();
            if (!hasUsableExtractedPayload(finalText)) {
                return ExtractionOutcome.fail("No readable text could be extracted from the PDF (blank scan or unreadable image).");
            }

            String overallSource = (usedDigital && usedOcr) ? "PDF_MIXED_OCR" : (usedOcr ? "TESSERACT_OCR" : "PDF_TEXT");
            return ExtractionOutcome.ok(finalText, overallSource, totalPages);

        } catch (InvalidPasswordException ex) {
            return ExtractionOutcome.fail("PDF is password-protected and cannot be opened without a password.");
        } catch (IOException ex) {
            return ExtractionOutcome.fail("PDF file is corrupted or malformed and could not be parsed.");
        } catch (OcrProcessingException ex) {
            return ExtractionOutcome.fail(ex.getMessage());
        } catch (Exception ex) {
            return ExtractionOutcome.fail("Document text extraction failed due to an unreadable PDF structure.");
        }
    }

    private ExtractionOutcome extractFromImage(Path imagePath) {
        try {
            BufferedImage img = ImageIO.read(imagePath.toFile());
            if (img == null || img.getWidth() <= 0 || img.getHeight() <= 0) {
                return ExtractionOutcome.fail("Image file is corrupted or unreadable.");
            }
            String ocrText = normalizeWhitespace(extractReadableImageText(img, imagePath));
            if (!hasUsableText(ocrText, 3)) {
                return ExtractionOutcome.fail("No readable text could be detected in the uploaded image via OCR.");
            }
            String formatted = "=== [Page 1 of 1 | Source: TESSERACT_OCR] ===\n" + ocrText;
            return ExtractionOutcome.ok(formatted, "TESSERACT_OCR", 1);
        } catch (IOException ex) {
            return ExtractionOutcome.fail("Image file could not be decoded for OCR.");
        } catch (OcrProcessingException ex) {
            return ExtractionOutcome.fail(ex.getMessage());
        } catch (Exception ex) {
            return ExtractionOutcome.fail("OCR processing failed for the uploaded image.");
        }
    }

    private String extractReadableImageText(BufferedImage img, Path originalPath) throws OcrProcessingException {
        Path ocrTarget = prepareImageForOcr(img, originalPath);
        String bestText = "";
        int bestScore = Integer.MIN_VALUE;
        try {
            String primary = normalizeWhitespace(runTesseractOcrWithPsm(ocrTarget, "6"));
            int primaryScore = scoreReadableText(primary);
            bestText = primary;
            bestScore = primaryScore;

            if (!hasUsableText(primary, 12) || primaryScore < 18) {
                for (String altPsm : List.of("4", "11")) {
                    String altText = normalizeWhitespace(runTesseractOcrWithPsm(ocrTarget, altPsm));
                    int altScore = scoreReadableText(altText);
                    if (altScore > bestScore) {
                        bestScore = altScore;
                        bestText = altText;
                    }
                }
            }

            // Try binarization only when grayscale OCR score is very low (e.g., high-contrast faded scan)
            if (bestScore < 10) {
                Path bwPath = createBinarizedImage(img);
                if (bwPath != null) {
                    try {
                        for (String bwPsm : List.of("6", "11")) {
                            String bwText = normalizeWhitespace(runTesseractOcrWithPsm(bwPath, bwPsm));
                            int bwScore = scoreReadableText(bwText);
                            if (bwScore > bestScore) {
                                bestScore = bwScore;
                                bestText = bwText;
                            }
                        }
                    } finally {
                        Files.deleteIfExists(bwPath);
                    }
                }
            }

            // If still very low readability, try 90 / 270 / 180 degree rotations for sideways/upside-down scans
            if (bestScore < 10) {
                for (int angle : List.of(90, 270, 180)) {
                    Path rotPath = createRotatedGrayImage(img, angle);
                    if (rotPath != null) {
                        try {
                            String rotText = normalizeWhitespace(runTesseractOcrWithPsm(rotPath, "6"));
                            int rotScore = scoreReadableText(rotText);
                            if (rotScore > bestScore) {
                                bestScore = rotScore;
                                bestText = rotText;
                            }
                        } finally {
                            Files.deleteIfExists(rotPath);
                        }
                    }
                }
            }
        } finally {
            if (!ocrTarget.equals(originalPath)) {
                Files.deleteIfExists(ocrTarget);
            }
        }
        return bestText;
    }

    private Path prepareImageForOcr(BufferedImage src, Path originalPath) {
        try {
            int w = src.getWidth();
            int h = src.getHeight();
            int scale = (w < 1400 || h < 1400) ? 2 : 1;
            int outW = Math.min(w * scale, 3600);
            int outH = Math.min(h * scale, 3600);

            BufferedImage gray = new BufferedImage(outW, outH, BufferedImage.TYPE_BYTE_GRAY);
            Graphics2D g = gray.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, outW, outH);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(src, 0, 0, outW, outH, null);
            g.dispose();

            int minLum = 255, maxLum = 0;
            for (int y = 0; y < outH; y++) {
                for (int x = 0; x < outW; x++) {
                    int v = gray.getRaster().getSample(x, y, 0);
                    if (v < minLum) minLum = v;
                    if (v > maxLum) maxLum = v;
                }
            }
            if (maxLum - minLum > 25) {
                float span = (float) (maxLum - minLum);
                for (int y = 0; y < outH; y++) {
                    for (int x = 0; x < outW; x++) {
                        int v = gray.getRaster().getSample(x, y, 0);
                        int stretched = Math.max(0, Math.min(255, Math.round(((v - minLum) / span) * 255f)));
                        gray.getRaster().setSample(x, y, 0, stretched);
                    }
                }
            }

            Path temp = Files.createTempFile("smartdocs-ocr-prep-", ".png");
            ImageIO.write(gray, "png", temp.toFile());
            return temp;
        } catch (Exception ignored) {
            return originalPath;
        }
    }

    private Path createRotatedGrayImage(BufferedImage src, int degrees) {
        try {
            double rads = Math.toRadians(degrees);
            double sin = Math.abs(Math.sin(rads));
            double cos = Math.abs(Math.cos(rads));
            int w = src.getWidth();
            int h = src.getHeight();
            int newW = Math.max(1, (int) Math.floor(w * cos + h * sin));
            int newH = Math.max(1, (int) Math.floor(h * cos + w * sin));

            BufferedImage rotated = new BufferedImage(newW, newH, BufferedImage.TYPE_BYTE_GRAY);
            Graphics2D g = rotated.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, newW, newH);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            AffineTransform at = new AffineTransform();
            at.translate(newW / 2.0, newH / 2.0);
            at.rotate(rads);
            at.translate(-w / 2.0, -h / 2.0);
            g.drawImage(src, at, null);
            g.dispose();

            Path temp = Files.createTempFile("smartdocs-ocr-rot-", ".png");
            ImageIO.write(rotated, "png", temp.toFile());
            return temp;
        } catch (Exception ex) {
            return null;
        }
    }

    private Path createBinarizedImage(BufferedImage src) {
        try {
            int w = src.getWidth();
            int h = src.getHeight();
            int scale = (w < 1400 || h < 1400) ? 2 : 1;
            int outW = Math.min(w * scale, 3600);
            int outH = Math.min(h * scale, 3600);
            BufferedImage bw = new BufferedImage(outW, outH, BufferedImage.TYPE_BYTE_BINARY);
            Graphics2D g = bw.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, outW, outH);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.drawImage(src, 0, 0, outW, outH, null);
            g.dispose();
            Path temp = Files.createTempFile("smartdocs-ocr-bw-", ".png");
            ImageIO.write(bw, "png", temp.toFile());
            return temp;
        } catch (Exception ex) {
            return null;
        }
    }

    private int scoreReadableText(String s) {
        if (s == null || s.isBlank()) return 0;
        int score = 0;
        for (String token : s.split("\\s+")) {
            String cleanTok = token.replaceAll("[^A-Za-z0-9]", "");
            if (cleanTok.length() >= 3) {
                score += cleanTok.length() * 3;
            } else if (cleanTok.length() == 2 && cleanTok.matches("[A-Za-z]{2}|\\d{2}")) {
                score += 1;
            } else if (!cleanTok.isEmpty()) {
                score -= 2;
            }
        }
        return score;
    }

    private String runTesseractOcr(Path imagePath) throws OcrProcessingException {
        return runTesseractOcrWithPsm(imagePath, "6");
    }

    private String runTesseractOcrWithPsm(Path imagePath, String psm) throws OcrProcessingException {
        Path exePath = Paths.get(tesseractExecutable);
        String cmd = Files.exists(exePath) ? exePath.toAbsolutePath().toString() : tesseractExecutable;

        List<String> command = new ArrayList<>();
        command.add(cmd);
        command.add(imagePath.toAbsolutePath().toString());
        command.add("stdout");
        command.add("-l");
        command.add(ocrLanguage);
        command.add("--psm");
        command.add(psm);

        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(true);

        Process process;
        try {
            process = pb.start();
        } catch (IOException e) {
            throw new OcrProcessingException("OCR engine is unavailable on the server.");
        }

        try (InputStream is = process.getInputStream()) {
            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                throw new OcrProcessingException("OCR timed out while reading the scanned document.");
            }
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = is.read(chunk)) != -1) {
                buffer.write(chunk, 0, n);
            }
            String output = buffer.toString(StandardCharsets.UTF_8);
            if (process.exitValue() != 0) {
                throw new OcrProcessingException("OCR engine could not extract text from the image.");
            }
            return output;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new OcrProcessingException("OCR processing was interrupted.");
        } catch (IOException e) {
            throw new OcrProcessingException("Failed reading OCR output stream.");
        }
    }

    private boolean hasUsableText(String text, int minAlnumChars) {
        if (text == null || text.isBlank()) {
            return false;
        }
        int alnum = 0;
        for (int i = 0; i < text.length(); i++) {
            if (Character.isLetterOrDigit(text.charAt(i))) {
                alnum++;
                if (alnum >= minAlnumChars) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean hasUsableExtractedPayload(String formattedText) {
        String withoutHeaders = formattedText.replaceAll("(?m)^=== \\[Page .*?\\] ===\\s*", "").trim();
        return hasUsableText(withoutHeaders, 3);
    }

    private String normalizeWhitespace(String raw) {
        if (raw == null) return "";
        return raw.replace("\r\n", "\n")
                .replaceAll("[ \\t]+", " ")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
    }

    private String getExtension(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "";
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static class OcrProcessingException extends Exception {
        OcrProcessingException(String message) {
            super(message);
        }
    }
}