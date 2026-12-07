package com.smartdocs.invoice.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.SignStyle;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class StructuredInvoiceExtractionService {

    public static class ExtractedLineItem {
        private int lineNumber;
        private String description;
        private BigDecimal quantity;
        private BigDecimal unitPrice;
        private BigDecimal lineAmount;

        public int getLineNumber() { return lineNumber; }
        public void setLineNumber(int lineNumber) { this.lineNumber = lineNumber; }

        public String getDescription() { return description; }
        public void setDescription(String description) { this.description = description; }

        public BigDecimal getQuantity() { return quantity; }
        public void setQuantity(BigDecimal quantity) { this.quantity = quantity; }

        public BigDecimal getUnitPrice() { return unitPrice; }
        public void setUnitPrice(BigDecimal unitPrice) { this.unitPrice = unitPrice; }

        public BigDecimal getLineAmount() { return lineAmount; }
        public void setLineAmount(BigDecimal lineAmount) { this.lineAmount = lineAmount; }
    }

    public static class StructuredExtractionResult {
        private boolean success;
        private String extractionSource;
        private String vendorName;
        private String invoiceNumber;
        private LocalDate invoiceDate;
        private LocalDate dueDate;
        private String currency;
        private String poNumber;
        private String billTo;
        private String shipTo;
        private BigDecimal subtotal;
        private BigDecimal taxAmount;
        private BigDecimal taxRate;
        private BigDecimal discountAmount;
        private BigDecimal totalAmount;
        private List lineItems = new ArrayList();
        private List missingFields = new ArrayList();
        private List uncertainOrConflictingFields = new ArrayList();
        private String statusNote;
        private String errorMessage;

        public boolean isSuccess() { return success; }
        public void setSuccess(boolean success) { this.success = success; }

        public String getExtractionSource() { return extractionSource; }
        public void setExtractionSource(String extractionSource) { this.extractionSource = extractionSource; }

        public String getVendorName() { return vendorName; }
        public void setVendorName(String vendorName) { this.vendorName = vendorName; }

        public String getInvoiceNumber() { return invoiceNumber; }
        public void setInvoiceNumber(String invoiceNumber) { this.invoiceNumber = invoiceNumber; }

        public LocalDate getInvoiceDate() { return invoiceDate; }
        public void setInvoiceDate(LocalDate invoiceDate) { this.invoiceDate = invoiceDate; }

        public LocalDate getDueDate() { return dueDate; }
        public void setDueDate(LocalDate dueDate) { this.dueDate = dueDate; }

        public String getCurrency() { return currency; }
        public void setCurrency(String currency) { this.currency = currency; }

        public String getPoNumber() { return poNumber; }
        public void setPoNumber(String poNumber) { this.poNumber = poNumber; }

        public String getBillTo() { return billTo; }
        public void setBillTo(String billTo) { this.billTo = billTo; }

        public String getShipTo() { return shipTo; }
        public void setShipTo(String shipTo) { this.shipTo = shipTo; }

        public BigDecimal getSubtotal() { return subtotal; }
        public void setSubtotal(BigDecimal subtotal) { this.subtotal = subtotal; }

        public BigDecimal getTaxAmount() { return taxAmount; }
        public void setTaxAmount(BigDecimal taxAmount) { this.taxAmount = taxAmount; }

        public BigDecimal getTaxRate() { return taxRate; }
        public void setTaxRate(BigDecimal taxRate) { this.taxRate = taxRate; }

        public BigDecimal getDiscountAmount() { return discountAmount; }
        public void setDiscountAmount(BigDecimal discountAmount) { this.discountAmount = discountAmount; }

        public BigDecimal getTotalAmount() { return totalAmount; }
        public void setTotalAmount(BigDecimal totalAmount) { this.totalAmount = totalAmount; }

        public List getLineItems() { return lineItems; }
        public void setLineItems(List lineItems) { this.lineItems = lineItems; }

        public List getMissingFields() { return missingFields; }
        public void setMissingFields(List missingFields) { this.missingFields = missingFields; }

        public List getUncertainOrConflictingFields() { return uncertainOrConflictingFields; }
        public void setUncertainOrConflictingFields(List uncertainOrConflictingFields) { this.uncertainOrConflictingFields = uncertainOrConflictingFields; }

        public String getStatusNote() { return statusNote; }
        public void setStatusNote(String statusNote) { this.statusNote = statusNote; }

        public String getErrorMessage() { return errorMessage; }
        public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    }

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String geminiApiKey;
    private final String geminiModel;
    private final String geminiBaseUrl;
    private final int timeoutSeconds;

    public StructuredInvoiceExtractionService(
            ObjectMapper objectMapper,
            @Value("${app.gemini.api-key:}") String geminiApiKey,
            @Value("${app.gemini.model:gemini-2.0-flash}") String geminiModel,
            @Value("${app.gemini.base-url:https://generativelanguage.googleapis.com/v1beta}") String geminiBaseUrl,
            @Value("${app.gemini.timeout-seconds:25}") int timeoutSeconds
    ) {
        this.objectMapper = objectMapper;
        this.geminiApiKey = geminiApiKey != null ? geminiApiKey.trim() : "";
        this.geminiModel = geminiModel != null ? geminiModel.trim() : "gemini-2.0-flash";
        this.geminiBaseUrl = geminiBaseUrl != null ? geminiBaseUrl.trim() : "https://generativelanguage.googleapis.com/v1beta";
        this.timeoutSeconds = Math.max(timeoutSeconds, 5);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(this.timeoutSeconds, 10)))
                .build();
    }

    public boolean isGeminiConfigured() {
        return !geminiApiKey.isEmpty();
    }

    public StructuredExtractionResult extractFields(String rawExtractedText, String documentExtractionSource) {
        if (rawExtractedText == null || rawExtractedText.isBlank()) {
            StructuredExtractionResult failed = new StructuredExtractionResult();
            failed.setSuccess(false);
            failed.setErrorMessage("No extracted document text available for structured field parsing.");
            return failed;
        }

        if (isGeminiConfigured()) {
            try {
                StructuredExtractionResult geminiResult = callGeminiWithRetry(rawExtractedText);
                enrichMissingAndAmbiguityMetadata(geminiResult, rawExtractedText);
                return geminiResult;
            } catch (GeminiApiException ex) {
                StructuredExtractionResult fallback = parseWithDeterministicFallback(rawExtractedText);
                fallback.setExtractionSource("RULE_FALLBACK");
                fallback.setStatusNote("Gemini API unavailable (" + ex.getSafeReason() + "); extracted via local rule fallback parser.");
                enrichMissingAndAmbiguityMetadata(fallback, rawExtractedText);
                return fallback;
            }
        }

        StructuredExtractionResult fallback = parseWithDeterministicFallback(rawExtractedText);
        fallback.setExtractionSource("RULE_FALLBACK");
        fallback.setStatusNote("GEMINI_API_KEY not configured on backend; extracted via local rule fallback parser.");
        enrichMissingAndAmbiguityMetadata(fallback, rawExtractedText);
        return fallback;
    }

    private StructuredExtractionResult callGeminiWithRetry(String rawText) throws GeminiApiException {
        GeminiApiException lastError = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                return executeSingleGeminiCall(rawText);
            } catch (GeminiApiException ex) {
                lastError = ex;
                if (!ex.isRetryable() || attempt == 2) {
                    throw ex;
                }
                try {
                    Thread.sleep(600L * attempt);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new GeminiApiException("Gemini request interrupted", false);
                }
            }
        }
        throw lastError != null ? lastError : new GeminiApiException("Gemini extraction failed", false);
    }

    private StructuredExtractionResult executeSingleGeminiCall(String rawText) throws GeminiApiException {
        try {
            String endpoint = geminiBaseUrl + "/models/" + geminiModel + ":generateContent?key=" + geminiApiKey;

            String prompt = "You are a strict financial invoice data extraction engine.\n"
                    + "Extract structured fields ONLY from the provided invoice text. Never invent or guess missing values.\n"
                    + "If a field is absent or unreadable, return null.\n"
                    + "If a field has conflicting or ambiguous values across the document (for example two different invoice numbers, dates, currencies, or totals), extract the primary value and record the conflict clearly in uncertain_or_conflicting_fields.\n"
                    + "Return ONLY valid JSON matching this exact schema:\n"
                    + "{\n"
                    + "  \"vendor_name\": string|null,\n"
                    + "  \"invoice_number\": string|null,\n"
                    + "  \"invoice_date\": \"YYYY-MM-DD\"|null,\n"
                    + "  \"due_date\": \"YYYY-MM-DD\"|null,\n"
                    + "  \"currency\": \"USD\"|\"INR\"|string|null,\n"
                    + "  \"po_number\": string|null,\n"
                    + "  \"bill_to\": string|null,\n"
                    + "  \"ship_to\": string|null,\n"
                    + "  \"subtotal\": number|null,\n"
                    + "  \"tax_amount\": number|null,\n"
                    + "  \"tax_rate\": number|null,\n"
                    + "  \"discount_amount\": number|null,\n"
                    + "  \"total_amount\": number|null,\n"
                    + "  \"line_items\": [{\"line_number\": int, \"description\": string|null, \"quantity\": number|null, \"unit_price\": number|null, \"line_amount\": number|null}],\n"
                    + "  \"uncertain_or_conflicting_fields\": [string]\n"
                    + "}\n\n"
                    + "INVOICE TEXT:\n" + rawText;

            Map payload = Map.of(
                    "contents", List.of(Map.of("parts", List.of(Map.of("text", prompt)))),
                    "generationConfig", Map.of(
                            "temperature", 0.0,
                            "responseMimeType", "application/json"
                    )
            );
            String requestBody = objectMapper.writeValueAsString(payload);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                    .build();

            HttpResponse response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            int code = response.statusCode();
            if (code == 429) {
                throw new GeminiApiException("rate-limited (HTTP 429)", true);
            }
            if (code >= 500) {
                throw new GeminiApiException("upstream server error (HTTP " + code + ")", true);
            }
            if (code == 400 || code == 401 || code == 403) {
                throw new GeminiApiException("invalid or unauthorized API key (HTTP " + code + ")", false);
            }
            if (code < 200 || code >= 300) {
                throw new GeminiApiException("unexpected HTTP status " + code, false);
            }

            JsonNode root = objectMapper.readTree(response.body().toString());
            JsonNode textNode = root.path("candidates").path(0).path("content").path("parts").path(0).path("text");
            if (textNode.isMissingNode() || textNode.asText().isBlank()) {
                throw new GeminiApiException("empty candidate payload from Gemini", false);
            }

            String jsonText = stripMarkdownFences(textNode.asText());
            return mapJsonToExtractionResult(jsonText, "GEMINI_API");

        } catch (GeminiApiException e) {
            throw e;
        } catch (java.net.http.HttpTimeoutException e) {
            throw new GeminiApiException("request timed out", true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GeminiApiException("request interrupted", false);
        } catch (Exception e) {
            throw new GeminiApiException("malformed response or connection failure", false);
        }
    }

    public StructuredExtractionResult mapJsonToExtractionResult(String jsonText, String sourceLabel) throws Exception {
        JsonNode node = objectMapper.readTree(stripMarkdownFences(jsonText));
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("Expected JSON object");
        }

        StructuredExtractionResult r = new StructuredExtractionResult();
        r.setSuccess(true);
        r.setExtractionSource(sourceLabel);
        r.setStatusNote("Extracted using " + sourceLabel + ".");
        r.setVendorName(getNullableText(node, "vendor_name"));
        r.setInvoiceNumber(getNullableText(node, "invoice_number"));
        r.setInvoiceDate(parseFlexibleDate(getNullableText(node, "invoice_date")));
        r.setDueDate(parseFlexibleDate(getNullableText(node, "due_date")));
        r.setCurrency(normalizeCurrency(getNullableText(node, "currency")));
        r.setPoNumber(getNullableText(node, "po_number"));
        r.setBillTo(getNullableText(node, "bill_to"));
        r.setShipTo(getNullableText(node, "ship_to"));
        r.setSubtotal(getNullableDecimal(node, "subtotal", 2));
        r.setTaxAmount(getNullableDecimal(node, "tax_amount", 2));
        r.setTaxRate(getNullableDecimal(node, "tax_rate", 3));
        r.setDiscountAmount(getNullableDecimal(node, "discount_amount", 2));
        r.setTotalAmount(getNullableDecimal(node, "total_amount", 2));

        JsonNode itemsNode = node.path("line_items");
        if (itemsNode.isArray()) {
            int idx = 1;
            for (JsonNode item : itemsNode) {
                ExtractedLineItem li = new ExtractedLineItem();
                li.setLineNumber(item.hasNonNull("line_number") ? item.get("line_number").asInt(idx) : idx);
                li.setDescription(getNullableText(item, "description"));
                li.setQuantity(getNullableDecimal(item, "quantity", 4));
                li.setUnitPrice(getNullableDecimal(item, "unit_price", 4));
                li.setLineAmount(getNullableDecimal(item, "line_amount", 2));
                if (li.getDescription() != null || li.getLineAmount() != null || li.getQuantity() != null) {
                    r.getLineItems().add(li);
                    idx++;
                }
            }
        }

        JsonNode uncertainNode = node.path("uncertain_or_conflicting_fields");
        if (uncertainNode.isArray()) {
            for (JsonNode u : uncertainNode) {
                if (u.isTextual() && !u.asText().isBlank()) {
                    r.getUncertainOrConflictingFields().add(u.asText().trim());
                }
            }
        }
        return r;
    }

    public StructuredExtractionResult parseWithDeterministicFallback(String rawText) {
        StructuredExtractionResult r = new StructuredExtractionResult();
        r.setSuccess(true);
        r.setExtractionSource("RULE_FALLBACK");

        String clean = rawText.replaceAll("(?m)^=== \\[Page .*?\\] ===\\s*", "").trim();

        // Vendor (supports common labels + clean top-line fallback, avoiding garbled OCR noise)
        String vendor = matchFirstGroup(clean, "(?im)^(?:Vendor(?:\\s*Name)?|Supplier(?:\\s*Name)?|From|Billed\\s*By|Merchant)\\s*[:\\-]\\s*(.+)$");
        if (!isLikelyCleanVendor(vendor)) {
            vendor = null;
        }
        if (vendor == null) {
            for (String line : clean.split("\\r?\\n")) {
                String t = line.trim();
                String upper = t.toUpperCase(Locale.ROOT);
                if (!t.isEmpty()
                        && !upper.startsWith("INVOICE")
                        && !upper.startsWith("TAX INVOICE")
                        && !upper.startsWith("BILL ")
                        && !upper.equals("BILL")
                        && !upper.startsWith("PAGE ")
                        && !upper.startsWith("BILL TO")
                        && !upper.startsWith("SHIP TO")
                        && !t.contains(":")
                        && isLikelyCleanVendor(t)) {
                    vendor = t;
                    break;
                }
            }
        }
        r.setVendorName(truncate(vendor, 255));

        // Invoice / Bill number + conflict check
        List invNums = matchAllGroups(
                clean,
                "(?im)(?:Invoice\\s*(?:No\\.?|Number|ID|#)|Bill\\s*(?:No\\.?|Number|ID|#)|Inv\\s*(?:No\\.?|ID|#)|Document\\s*(?:No\\.?|Number|#))\\s*[:\\-]?\\s*([A-Z0-9][A-Z0-9\\-_/]{1,50})"
        );
        if (invNums.isEmpty()) {
            String standaloneInv = matchFirstGroup(clean, "(?m)\\b((?:INV|BILL)-[A-Z0-9\\-_]{2,40})\\b");
            if (standaloneInv != null) invNums.add(standaloneInv);
        }
        if (!invNums.isEmpty()) {
            r.setInvoiceNumber(truncate(invNums.get(0).toString(), 100));
            Set uniqueInv = new LinkedHashSet(invNums);
            if (uniqueInv.size() > 1) {
                r.getUncertainOrConflictingFields().add("Conflicting invoice numbers detected: " + String.join(", ", uniqueInv));
            }
        }

        // Dates (supports numeric and month-name formats + common label variants)
        String dateTokenRegex = "([0-9]{4}-[0-9]{2}-[0-9]{2}|[0-9]{1,2}[/\\-][0-9]{1,2}[/\\-][0-9]{2,4}|[A-Za-z]{3,9}\\.?\\s+[0-9]{1,2},?\\s+[0-9]{4}|[0-9]{1,2}\\s+[A-Za-z]{3,9}\\.?\\s+[0-9]{4})";
        String invDateStr = matchFirstGroup(clean, "(?im)(?:Invoice\\s*Date|Bill\\s*Date|Issue\\s*Date|Dated|Date)\\s*[:\\-]?\\s*" + dateTokenRegex);
        r.setInvoiceDate(parseFlexibleDate(invDateStr));

        String dueDateStr = matchFirstGroup(clean, "(?im)(?:Due\\s*Date|Payment\\s*Due|Due\\s*On|Pay\\s*By)\\s*[:\\-]?\\s*" + dateTokenRegex);
        r.setDueDate(parseFlexibleDate(dueDateStr));

        // Currency + conflict check
        Set detectedCurrencies = new LinkedHashSet();
        if (clean.contains("₹") || clean.contains("â‚¹") || Pattern.compile("\\bINR\\b", Pattern.CASE_INSENSITIVE).matcher(clean).find()) {
            detectedCurrencies.add("INR");
        }
        if (clean.contains("$") || Pattern.compile("\\bUSD\\b", Pattern.CASE_INSENSITIVE).matcher(clean).find()) {
            detectedCurrencies.add("USD");
        }
        if (clean.contains("€") || clean.contains("â‚¬") || Pattern.compile("\\bEUR\\b", Pattern.CASE_INSENSITIVE).matcher(clean).find()) {
            detectedCurrencies.add("EUR");
        }
        if (!detectedCurrencies.isEmpty()) {
            r.setCurrency(detectedCurrencies.iterator().next().toString());
            if (detectedCurrencies.size() > 1) {
                r.getUncertainOrConflictingFields().add("Multiple currencies detected in document: " + String.join(", ", detectedCurrencies));
            }
        }

        // PO Number
        String po = matchFirstGroup(clean, "(?im)(?:PO\\s*(?:No\\.?|Number|ID|#)|Purchase\\s*Order(?:\\s*(?:No\\.?|Number|#))?)\\s*[:\\-]?\\s*([A-Z0-9\\-_/]+)");
        r.setPoNumber(truncate(po, 100));

        // Bill To / Ship To
        r.setBillTo(truncate(matchFirstGroup(clean, "(?im)Bill\\s*To\\s*[:\\-]?\\s*(.+)"), 500));
        r.setShipTo(truncate(matchFirstGroup(clean, "(?im)Ship\\s*To\\s*[:\\-]?\\s*(.+)"), 500));

        // Amounts
        r.setSubtotal(extractLabeledAmount(clean, "(?im)(?:Sub\\s*total|Subtotal|Net\\s*Amount|Taxable\\s*Amount)\\s*[:\\-]?\\s*(?:USD|INR|EUR|\\$|₹|€|â‚¹|â‚¬)?\\s*([0-9,]+(?:\\.[0-9]{1,2})?)"));
        BigDecimal taxAmt = extractLabeledAmount(clean, "(?im)(?:Tax\\s*Amount|Total\\s*Tax|GST|VAT|IGST|Sales\\s*Tax|Tax)\\s*(?:\\([0-9.]+%\\))?\\s*[:\\-]?\\s*(?:USD|INR|EUR|\\$|₹|€|â‚¹|â‚¬)?\\s*([0-9,]+(?:\\.[0-9]{1,2})?)");
        if (taxAmt == null) {
            BigDecimal cgst = extractLabeledAmount(clean, "(?im)\\bCGST\\b\\s*(?:\\([0-9.]+%\\))?\\s*[:\\-]?\\s*(?:USD|INR|EUR|\\$|₹|€|â‚¹|â‚¬)?\\s*([0-9,]+(?:\\.[0-9]{1,2})?)");
            BigDecimal sgst = extractLabeledAmount(clean, "(?im)\\bSGST\\b\\s*(?:\\([0-9.]+%\\))?\\s*[:\\-]?\\s*(?:USD|INR|EUR|\\$|₹|€|â‚¹|â‚¬)?\\s*([0-9,]+(?:\\.[0-9]{1,2})?)");
            if (cgst != null || sgst != null) {
                taxAmt = (cgst != null ? cgst : BigDecimal.ZERO).add(sgst != null ? sgst : BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
            }
        }
        r.setTaxAmount(taxAmt);
        r.setTaxRate(extractLabeledAmount(clean, "(?im)(?:Tax\\s*Rate|GST|VAT|IGST|Tax)\\s*\\(?([0-9]+(?:\\.[0-9]{1,3})?)\\s*%\\)?"));
        r.setDiscountAmount(extractLabeledAmount(clean, "(?im)(?:Discount)\\s*[:\\-]?\\s*-?\\s*(?:USD|INR|EUR|\\$|₹|€|â‚¹|â‚¬)?\\s*([0-9,]+(?:\\.[0-9]{1,2})?)"));

        List totals = matchAllAmounts(clean, "(?im)^(?:Grand\\s*Total|Total\\s*Amount|Total\\s*Due|Amount\\s*Due|Balance\\s*Due|Net\\s*Payable|Total)\\s*[:\\-]?\\s*(?:USD|INR|EUR|\\$|₹|€|â‚¹|â‚¬)?\\s*(-?[0-9,]+(?:\\.[0-9]{1,2})?)");
        if (!totals.isEmpty()) {
            BigDecimal chosenTotal = (BigDecimal) totals.get(totals.size() - 1);
            r.setTotalAmount(chosenTotal);
            Set uniqueTotals = new LinkedHashSet(totals);
            if (uniqueTotals.size() > 1) {
                r.getUncertainOrConflictingFields().add("Multiple total amounts found in text: " + uniqueTotals);
            }
        }

        // Line items
        Pattern linePattern = Pattern.compile(
                "(?im)^(?:\\d+[\\.)]\\s*|Item\\s*[:\\-]\\s*)?([A-Za-z][A-Za-z0-9 &\\-/(),]{2,120}?)\\s*(?:\\||\\s{2,}|-)\\s*(?:Qty\\s*[:\\-]?\\s*)?([0-9]+(?:\\.[0-9]+)?)\\s*(?:x|\\*|@|\\||\\s{2,})\\s*(?:Unit(?:\\s*Price)?\\s*[:\\-]?\\s*)?(?:USD|INR|EUR|\\$|₹|€|â‚¹|â‚¬)?\\s*([0-9,]+(?:\\.[0-9]{1,4})?)\\s*(?:=|\\||\\s{2,})\\s*(?:Amount\\s*[:\\-]?\\s*)?(?:USD|INR|EUR|\\$|₹|€|â‚¹|â‚¬)?\\s*([0-9,]+(?:\\.[0-9]{1,2})?)\\s*$"
        );
        Matcher lm = linePattern.matcher(clean);
        int lineNum = 1;
        while (lm.find()) {
            String desc = lm.group(1).trim();
            String upperDesc = desc.toUpperCase(Locale.ROOT);
            if (upperDesc.startsWith("SUBTOTAL") || upperDesc.startsWith("TAX") || upperDesc.startsWith("TOTAL") || upperDesc.startsWith("DISCOUNT")) {
                continue;
            }
            ExtractedLineItem li = new ExtractedLineItem();
            li.setLineNumber(lineNum++);
            li.setDescription(truncate(desc, 500));
            li.setQuantity(parseDecimal(lm.group(2), 4));
            li.setUnitPrice(parseDecimal(lm.group(3), 4));
            li.setLineAmount(parseDecimal(lm.group(4), 2));
            r.getLineItems().add(li);
        }

        return r;
    }

    private boolean isLikelyCleanVendor(String candidate) {
        if (candidate == null) return false;
        String t = candidate.trim();
        if (t.length() < 2 || t.length() > 120) return false;
        int letters = 0;
        int digits = 0;
        int weird = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (Character.isLetter(c)) letters++;
            else if (Character.isDigit(c)) digits++;
            else if (!Character.isWhitespace(c) && "&.,-/()".indexOf(c) < 0) weird++;
        }
        return letters >= 2 && weird <= 2 && letters >= digits;
    }
    private void enrichMissingAndAmbiguityMetadata(StructuredExtractionResult r, String rawText) {
        List missing = new ArrayList();
        if (isBlank(r.getVendorName())) missing.add("vendor_name");
        if (isBlank(r.getInvoiceNumber())) missing.add("invoice_number");
        if (r.getInvoiceDate() == null) missing.add("invoice_date");
        if (r.getDueDate() == null) missing.add("due_date");
        if (isBlank(r.getCurrency())) missing.add("currency");
        if (isBlank(r.getPoNumber())) missing.add("po_number");
        if (isBlank(r.getBillTo())) missing.add("bill_to");
        if (isBlank(r.getShipTo())) missing.add("ship_to");
        if (r.getLineItems().isEmpty()) missing.add("line_items");
        if (r.getSubtotal() == null) missing.add("subtotal");
        if (r.getTaxAmount() == null) missing.add("tax_amount");
        if (r.getTotalAmount() == null) missing.add("total_amount");
        r.setMissingFields(missing);

        if (rawText != null && (rawText.toUpperCase(Locale.ROOT).contains("AMBIGUOUS")
                || rawText.toUpperCase(Locale.ROOT).contains("CONFLICT")
                || rawText.toUpperCase(Locale.ROOT).contains("TBD"))) {
            String markerNote = "Document text contains explicit ambiguity/TBD markers requiring human review.";
            if (!r.getUncertainOrConflictingFields().contains(markerNote)) {
                r.getUncertainOrConflictingFields().add(markerNote);
            }
        }
    }

    private String stripMarkdownFences(String text) {
        String trimmed = text.trim();
        if (trimmed.startsWith("```")) {
            trimmed = trimmed.replaceFirst("^```(?:json)?\\s*", "");
            trimmed = trimmed.replaceFirst("\\s*```$", "");
        }
        return trimmed.trim();
    }

    private String getNullableText(JsonNode node, String field) {
        JsonNode f = node.path(field);
        if (f.isMissingNode() || f.isNull()) return null;
        String val = f.asText().trim();
        if (val.isEmpty() || "null".equalsIgnoreCase(val) || "N/A".equalsIgnoreCase(val)) return null;
        return val;
    }

    private BigDecimal getNullableDecimal(JsonNode node, String field, int scale) {
        JsonNode f = node.path(field);
        if (f.isMissingNode() || f.isNull()) return null;
        if (f.isNumber()) {
            return f.decimalValue().setScale(scale, RoundingMode.HALF_UP);
        }
        return parseDecimal(f.asText(), scale);
    }

    private BigDecimal parseDecimal(String raw, int scale) {
        if (raw == null || raw.isBlank()) return null;
        String cleaned = raw.replaceAll("[^0-9.\\-]", "");
        if (cleaned.isEmpty() || "-".equals(cleaned) || ".".equals(cleaned)) return null;
        try {
            return new BigDecimal(cleaned).setScale(scale, RoundingMode.HALF_UP);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private LocalDate parseFlexibleDate(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String trimmed = raw.trim().replaceAll("(?i)\\b([A-Za-z]{3,9})\\.", "$1");
        DateTimeFormatter monthDayYear = new DateTimeFormatterBuilder()
                .parseCaseInsensitive()
                .appendPattern("MMM")
                .optionalStart().appendPattern("MMMM").optionalEnd()
                .appendLiteral(' ')
                .appendValue(java.time.temporal.ChronoField.DAY_OF_MONTH, 1, 2, SignStyle.NOT_NEGATIVE)
                .optionalStart().appendLiteral(',').optionalEnd()
                .appendLiteral(' ')
                .appendValue(java.time.temporal.ChronoField.YEAR, 4)
                .toFormatter(Locale.ENGLISH);
        DateTimeFormatter dayMonthYear = new DateTimeFormatterBuilder()
                .parseCaseInsensitive()
                .appendValue(java.time.temporal.ChronoField.DAY_OF_MONTH, 1, 2, SignStyle.NOT_NEGATIVE)
                .appendLiteral(' ')
                .appendPattern("MMM")
                .optionalStart().appendPattern("MMMM").optionalEnd()
                .appendLiteral(' ')
                .appendValue(java.time.temporal.ChronoField.YEAR, 4)
                .toFormatter(Locale.ENGLISH);
        List formatters = List.of(
                DateTimeFormatter.ISO_LOCAL_DATE,
                DateTimeFormatter.ofPattern("dd/MM/yyyy"),
                DateTimeFormatter.ofPattern("MM/dd/yyyy"),
                DateTimeFormatter.ofPattern("dd-MM-yyyy"),
                DateTimeFormatter.ofPattern("MM-dd-yyyy"),
                DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH),
                DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH),
                DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH),
                monthDayYear,
                dayMonthYear
        );
        for (Object fmtObj : formatters) {
            DateTimeFormatter fmt = (DateTimeFormatter) fmtObj;
            try {
                return LocalDate.parse(trimmed, fmt);
            } catch (DateTimeParseException ignored) {
            }
        }
        return null;
    }
    private String normalizeCurrency(String raw) {
        if (raw == null) return null;
        String u = raw.trim().toUpperCase(Locale.ROOT);
        if (u.contains("INR") || u.contains("₹") || u.contains("RUPEE")) return "INR";
        if (u.contains("USD") || u.contains("$") || u.contains("DOLLAR")) return "USD";
        if (u.contains("EUR") || u.contains("€")) return "EUR";
        return truncate(u, 10);
    }

    private String matchFirstGroup(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        if (m.find() && m.groupCount() >= 1) {
            String val = m.group(1).trim();
            return val.isEmpty() ? null : val;
        }
        return null;
    }

    private List matchAllGroups(String text, String regex) {
        List list = new ArrayList();
        Matcher m = Pattern.compile(regex).matcher(text);
        while (m.find() && m.groupCount() >= 1) {
            String val = m.group(1).trim();
            if (!val.isEmpty()) list.add(val);
        }
        return list;
    }

    private BigDecimal extractLabeledAmount(String text, String regex) {
        String match = matchFirstGroup(text, regex);
        return parseDecimal(match, 2);
    }

    private List matchAllAmounts(String text, String regex) {
        List list = new ArrayList();
        Matcher m = Pattern.compile(regex).matcher(text);
        while (m.find() && m.groupCount() >= 1) {
            BigDecimal bd = parseDecimal(m.group(1), 2);
            if (bd != null) list.add(bd);
        }
        return list;
    }

    private String truncate(String s, int maxLen) {
        if (s == null) return null;
        return s.length() > maxLen ? s.substring(0, maxLen) : s;
    }

    private boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static class GeminiApiException extends Exception {
        private final String safeReason;
        private final boolean retryable;

        GeminiApiException(String safeReason, boolean retryable) {
            super(safeReason);
            this.safeReason = safeReason;
            this.retryable = retryable;
        }

        public String getSafeReason() { return safeReason; }
        public boolean isRetryable() { return retryable; }
    }
}