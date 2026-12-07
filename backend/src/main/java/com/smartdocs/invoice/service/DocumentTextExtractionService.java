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
                    BufferedImage pageImage = renderer.renderImageWithDPI(page - 1, 250f, ImageType.RGB);
                    Path tempImg = Files.createTempFile("smartdocs-pdf-page-", ".png");
                    try {
                        ImageIO.write(pageImage, "png", tempImg.toFile());
                        String ocrText = runTesseractOcr(tempImg);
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
            Path ocrTarget = prepareImageForOcr(img, imagePath);
            String ocrText;
            try {
                ocrText = normalizeWhitespace(runTesseractOcrWithPsm(ocrTarget, "6"));
                if (!hasUsableText(ocrText, 8)) {
                    String psm4 = normalizeWhitespace(runTesseractOcrWithPsm(ocrTarget, "4"));
                    if (scoreReadableText(psm4) > scoreReadableText(ocrText)) {
                        ocrText = psm4;
                    }
                }
            } finally {
                if (!ocrTarget.equals(imagePath)) {
                    Files.deleteIfExists(ocrTarget);
                }
            }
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

    private Path prepareImageForOcr(BufferedImage src, Path originalPath) {
        try {
            int w = src.getWidth();
            int h = src.getHeight();
            int scale = (w < 1200 || h < 1200) ? 2 : 1;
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

            Path temp = Files.createTempFile("smartdocs-ocr-prep-", ".png");
            ImageIO.write(gray, "png", temp.toFile());
            return temp;
        } catch (Exception ignored) {
            return originalPath;
        }
    }

    private int scoreReadableText(String s) {
        if (s == null || s.isBlank()) return 0;
        int score = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c)) score += 2;
            else if (Character.isWhitespace(c)) score += 1;
        }
        return score;
    }

    private String runTesseractOcr(Path imagePath) throws OcrProcessingException {
        return runTesseractOcrWithPsm(imagePath, "6");
    }

    private String runTesseractOcrWithPsm(Path imagePath, String psm) throws OcrProcessingException {
        Path exePath = Paths.get(tesseractExecutable);
        String cmd = Files.exists(exePath) ? exePath.toAbsolutePath().toString() : tesseractExecutable;

        List command = new ArrayList();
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