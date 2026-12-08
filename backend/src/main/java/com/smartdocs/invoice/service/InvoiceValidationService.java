package com.smartdocs.invoice.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.smartdocs.invoice.entity.Invoice;
import com.smartdocs.invoice.entity.InvoiceLineItem;
import com.smartdocs.invoice.entity.ValidationIssue;
import com.smartdocs.invoice.repository.InvoiceLineItemRepository;
import com.smartdocs.invoice.repository.InvoiceRepository;
import com.smartdocs.invoice.repository.ValidationIssueRepository;

@Service
public class InvoiceValidationService {

    public static final BigDecimal MONEY_TOLERANCE = new BigDecimal("0.02");
    public static final BigDecimal HIGH_AMOUNT_THRESHOLD = new BigDecimal("10000000.00");

    public static class ValidationFinding {
        private String ruleCode;
        private String severity;
        private String fieldName;
        private String foundValue;
        private String expectedValue;
        private String whatWasFound;
        private String whyItMatters;
        private boolean humanReviewRequired;

        public String getRuleCode() { return ruleCode; }
        public void setRuleCode(String ruleCode) { this.ruleCode = ruleCode; }

        public String getSeverity() { return severity; }
        public void setSeverity(String severity) { this.severity = severity; }

        public String getFieldName() { return fieldName; }
        public void setFieldName(String fieldName) { this.fieldName = fieldName; }

        public String getFoundValue() { return foundValue; }
        public void setFoundValue(String foundValue) { this.foundValue = foundValue; }

        public String getExpectedValue() { return expectedValue; }
        public void setExpectedValue(String expectedValue) { this.expectedValue = expectedValue; }

        public String getWhatWasFound() { return whatWasFound; }
        public void setWhatWasFound(String whatWasFound) { this.whatWasFound = whatWasFound; }

        public String getWhyItMatters() { return whyItMatters; }
        public void setWhyItMatters(String whyItMatters) { this.whyItMatters = whyItMatters; }

        public boolean isHumanReviewRequired() { return humanReviewRequired; }
        public void setHumanReviewRequired(boolean humanReviewRequired) { this.humanReviewRequired = humanReviewRequired; }
    }

    public static class ValidationSummary {
        private Long invoiceId;
        private String processingStatus;
        private String validationOutcome;
        private String outcomeLabel;
        private String reviewStatus;
        private String paymentStatus;
        private boolean humanReviewRequired;
        private List<ValidationFinding> issues = new ArrayList<>();

        public Long getInvoiceId() { return invoiceId; }
        public void setInvoiceId(Long invoiceId) { this.invoiceId = invoiceId; }

        public String getProcessingStatus() { return processingStatus; }
        public void setProcessingStatus(String processingStatus) { this.processingStatus = processingStatus; }

        public String getValidationOutcome() { return validationOutcome; }
        public void setValidationOutcome(String validationOutcome) { this.validationOutcome = validationOutcome; }

        public String getOutcomeLabel() { return outcomeLabel; }
        public void setOutcomeLabel(String outcomeLabel) { this.outcomeLabel = outcomeLabel; }

        public String getReviewStatus() { return reviewStatus; }
        public void setReviewStatus(String reviewStatus) { this.reviewStatus = reviewStatus; }

        public String getPaymentStatus() { return paymentStatus; }
        public void setPaymentStatus(String paymentStatus) { this.paymentStatus = paymentStatus; }

        public boolean isHumanReviewRequired() { return humanReviewRequired; }
        public void setHumanReviewRequired(boolean humanReviewRequired) { this.humanReviewRequired = humanReviewRequired; }

        public List<ValidationFinding> getIssues() { return issues; }
        public void setIssues(List<ValidationFinding> issues) { this.issues = issues; }
    }

    private final InvoiceRepository invoiceRepository;
    private final InvoiceLineItemRepository lineItemRepository;
    private final ValidationIssueRepository validationIssueRepository;

    public InvoiceValidationService(
            InvoiceRepository invoiceRepository,
            InvoiceLineItemRepository lineItemRepository,
            ValidationIssueRepository validationIssueRepository
    ) {
        this.invoiceRepository = invoiceRepository;
        this.lineItemRepository = lineItemRepository;
        this.validationIssueRepository = validationIssueRepository;
    }

    public static boolean looksLikeRecognizableInvoice(Invoice invoice) {
        if (invoice == null) return false;
        String text = invoice.getRawExtractedText();
        String stripped = isBlankStatic(text)
                ? ""
                : text.replaceAll("(?m)^=== \\[Page .*?\\] ===\\s*", "").trim();

        String alnumOnly = stripped.replaceAll("[^A-Za-z0-9]", "");
        if (alnumOnly.length() < 6) {
            return false;
        }

        boolean looksLikeNonInvoicePage = Pattern.compile(
                "\\b(?:chapter|textbook|exercise|question|answer|theorem|definition|syllabus|lecture|homework|problem\\s*set|python\\s+3\\.|setup|installer|wizard|next\\s*>|taskbar|browser)\\b",
                Pattern.CASE_INSENSITIVE
        ).matcher(stripped).find();

        Matcher strongInvoiceCueMatcher = Pattern.compile(
                "\\b(?:invoice|tax\\s+invoice|bill|food\\s+bill|cash\\s+memo|receipt|subtotal|sub\\s*total|total\\s+due|amount\\s+due|grand\\s+total|total\\s+amount|balance\\s+due|amount\\s+payable|net\\s+payable|cgst|sgst|igst|gst|gstin|vat|po\\s*(?:no|number|#)|due\\s+date|invoice\\s+date|inv[-_ ]?\\d+|inr|usd|eur|gbp|rs\\.?)\\b|[\\$\\u20B9\\u20AC\\u00A3]",
                Pattern.CASE_INSENSITIVE
        ).matcher(stripped);

        int strongCueCount = 0;
        while (strongInvoiceCueMatcher.find()) {
            strongCueCount++;
        }

        boolean hasCurrencyAndAmount = Pattern.compile(
                "(?:[\\$\\u20B9\\u20AC\\u00A3]|\\b(?:INR|USD|EUR|GBP|Rs\\.?)\\b)\\s*[0-9]+(?:,[0-9]{2,3})*(?:\\.[0-9]{1,2})?",
                Pattern.CASE_INSENSITIVE
        ).matcher(stripped).find();

        boolean hasInvoiceNumberPattern = !isBlankStatic(invoice.getInvoiceNumber())
                && Pattern.compile("\\b(?:INV|BILL|RCPT|REC|CHK|VCH)[\\-_#]?[A-Z0-9]{2,}\\b", Pattern.CASE_INSENSITIVE)
                .matcher(invoice.getInvoiceNumber().trim()).find();

        boolean hasCoreInvoicePair = (invoice.getTotalAmount() != null || hasCurrencyAndAmount)
                && (!isBlankStatic(invoice.getVendorName()) || hasInvoiceNumberPattern || strongCueCount >= 1);

        if (looksLikeNonInvoicePage && strongCueCount < 2 && !hasInvoiceNumberPattern) {
            return false;
        }

        return strongCueCount >= 1 || hasInvoiceNumberPattern || hasCoreInvoicePair;
    }

    private boolean hasAllFiveRequiredFields(Invoice inv) {
        return !isBlank(inv.getVendorName())
                && !isBlank(inv.getInvoiceNumber())
                && inv.getInvoiceDate() != null
                && !isBlank(inv.getCurrency())
                && inv.getTotalAmount() != null;
    }

    @Transactional
    public ValidationSummary validateAndPersist(Long invoiceId, List<String> uncertainOrConflictingNotes) {
        Invoice invoice = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new IllegalArgumentException("Invoice not found: " + invoiceId));

        if (!looksLikeRecognizableInvoice(invoice)) {
            validationIssueRepository.deleteByInvoiceId(invoiceId);
            lineItemRepository.deleteByInvoiceId(invoiceId);
            invoice.setProcessingStatus("COMPLETED");
            invoice.setValidationOutcome("INVALID_DOCUMENT");
            invoice.setErrorMessage("Not an invoice");
            if (isBlank(invoice.getReviewStatus())) {
                invoice.setReviewStatus("NOT_REVIEWED");
            }
            if (isBlank(invoice.getPaymentStatus())) {
                invoice.setPaymentStatus("NOT_PAID");
            }
            invoiceRepository.save(invoice);

            ValidationSummary redSummary = new ValidationSummary();
            redSummary.setInvoiceId(invoice.getId());
            redSummary.setProcessingStatus(invoice.getProcessingStatus());
            redSummary.setValidationOutcome(invoice.getValidationOutcome());
            redSummary.setOutcomeLabel(toHumanOutcomeLabel("INVALID_DOCUMENT"));
            redSummary.setReviewStatus(invoice.getReviewStatus());
            redSummary.setPaymentStatus(invoice.getPaymentStatus());
            redSummary.setHumanReviewRequired(true);
            redSummary.setIssues(List.of());
            return redSummary;
        }

        List<InvoiceLineItem> lineItems = lineItemRepository.findByInvoiceIdOrderByLineNumberAsc(invoiceId);
        List<ValidationFinding> findings = new ArrayList<>();

        checkMissingRequiredFields(invoice, findings);
        checkLineItemArithmetic(lineItems, findings);
        checkLineItemsMatchSubtotal(invoice, lineItems, findings);
        checkGrandTotalReconciliation(invoice, findings);
        checkSuspiciousTotals(invoice, findings);
        checkInvoiceAndDueDates(invoice, findings);
        checkVendorAndInvoiceNumberDuplicates(invoice, findings);
        checkFileHashDuplicates(invoice, findings);

        if (!isBlank(invoice.getVendorName()) && invoice.getVendorName().trim().length() < 2) {
            findings.add(finding(
                    "LOW_CONFIDENCE_VENDOR_NAME", "WARNING", "vendor_name",
                    invoice.getVendorName().trim(), "Clear vendor or merchant name",
                    "Extracted vendor name \"" + invoice.getVendorName().trim() + "\" is unclear or incomplete.",
                    "Unclear vendor identification requires human review before payment."
            ));
        }

        checkExtractionUncertaintyAndConflicts(uncertainOrConflictingNotes, findings);

        validationIssueRepository.deleteByInvoiceId(invoiceId);
        for (ValidationFinding f : findings) {
            ValidationIssue entity = new ValidationIssue();
            entity.setInvoice(invoice);
            entity.setRuleCode(f.getRuleCode());
            entity.setSeverity(f.getSeverity());
            entity.setFieldName(f.getFieldName());
            entity.setWhatWasFound(f.getWhatWasFound());
            entity.setWhyItMatters(f.getWhyItMatters());
            validationIssueRepository.save(entity);
        }

        boolean allFivePresent = hasAllFiveRequiredFields(invoice);
        String outcome = allFivePresent ? "NO_ISSUES_DETECTED" : "NEEDS_HUMAN_REVIEW";
        invoice.setProcessingStatus("COMPLETED");
        invoice.setValidationOutcome(outcome);
        invoice.setErrorMessage(null);
        if (isBlank(invoice.getReviewStatus())) {
            invoice.setReviewStatus("NOT_REVIEWED");
        }
        if (isBlank(invoice.getPaymentStatus())) {
            invoice.setPaymentStatus("NOT_PAID");
        }
        invoiceRepository.save(invoice);

        return buildSummary(invoice, findings);
    }

    public ValidationSummary getValidationSummary(Long invoiceId) {
        Invoice invoice = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new IllegalArgumentException("Invoice not found: " + invoiceId));
        List<ValidationIssue> persisted = validationIssueRepository.findByInvoiceIdOrderByIdAsc(invoiceId);
        List<ValidationFinding> findings = new ArrayList<>();
        for (ValidationIssue vi : persisted) {
            ValidationFinding f = new ValidationFinding();
            f.setRuleCode(vi.getRuleCode());
            f.setSeverity(vi.getSeverity());
            f.setFieldName(vi.getFieldName());
            f.setWhatWasFound(vi.getWhatWasFound());
            f.setWhyItMatters(vi.getWhyItMatters());
            f.setHumanReviewRequired(true);
            findings.add(f);
        }
        return buildSummary(invoice, findings);
    }

    private void checkMissingRequiredFields(Invoice inv, List<ValidationFinding> findings) {
        if (isBlank(inv.getVendorName())) {
            findings.add(finding(
                    "MISSING_REQUIRED_FIELD", "ERROR", "vendor_name",
                    "MISSING", "Non-empty vendor or supplier name",
                    "Vendor name is missing from the extracted invoice fields.",
                    "Vendor name is required to verify who issued the invoice."
            ));
        }
        if (isBlank(inv.getInvoiceNumber())) {
            findings.add(finding(
                    "MISSING_REQUIRED_FIELD", "ERROR", "invoice_number",
                    "MISSING", "Unique supplier invoice number",
                    "Invoice number is missing or could not be read from the document.",
                    "Invoice number is required to uniquely identify the invoice and prevent duplicates."
            ));
        }
        if (inv.getInvoiceDate() == null) {
            findings.add(finding(
                    "MISSING_REQUIRED_FIELD", "ERROR", "invoice_date",
                    "MISSING", "Valid invoice date (YYYY-MM-DD)",
                    "Invoice date is missing or unreadable.",
                    "Invoice date is required to verify billing date and payment timing."
            ));
        }
        if (isBlank(inv.getCurrency())) {
            findings.add(finding(
                    "MISSING_REQUIRED_FIELD", "ERROR", "currency",
                    "MISSING", "Currency code (e.g., INR, USD)",
                    "Currency is missing or could not be determined.",
                    "Currency is required to interpret the total due accurately."
            ));
        }
        if (inv.getTotalAmount() == null) {
            findings.add(finding(
                    "MISSING_REQUIRED_FIELD", "ERROR", "total_amount",
                    "MISSING", "Numeric total due",
                    "Total due is missing or unreadable.",
                    "Total due is required to verify the payable amount."
            ));
        }
    }

    private void checkLineItemArithmetic(List<InvoiceLineItem> lineItems, List<ValidationFinding> findings) {
        for (InvoiceLineItem item : lineItems) {
            BigDecimal qty = item.getQuantity();
            BigDecimal unit = item.getUnitPrice();
            BigDecimal statedAmount = item.getLineAmount();

            if (qty != null && unit != null && statedAmount != null) {
                BigDecimal expected = qty.multiply(unit).setScale(2, RoundingMode.HALF_UP);
                BigDecimal diff = statedAmount.subtract(expected).abs();
                if (diff.compareTo(MONEY_TOLERANCE) > 0) {
                    String desc = item.getDescription() != null ? item.getDescription() : ("Line #" + item.getLineNumber());
                    findings.add(finding(
                            "LINE_ITEM_MATH_MISMATCH", "ERROR", "line_items[" + item.getLineNumber() + "].line_amount",
                            statedAmount.toPlainString(), expected.toPlainString(),
                            "Line " + item.getLineNumber() + " (" + desc + "): quantity " + qty.stripTrailingZeros().toPlainString()
                                    + " x unit price " + unit.toPlainString() + " equals " + expected.toPlainString()
                                    + ", but stated line amount is " + statedAmount.toPlainString() + " (difference: " + diff.toPlainString() + ").",
                            "Line-item arithmetic discrepancy requires human review."
                    ));
                }
            }
        }
    }

    private void checkLineItemsMatchSubtotal(Invoice inv, List<InvoiceLineItem> lineItems, List<ValidationFinding> findings) {
        if (lineItems.isEmpty() || inv.getSubtotal() == null) {
            return;
        }
        BigDecimal sum = BigDecimal.ZERO;
        int counted = 0;
        for (InvoiceLineItem item : lineItems) {
            if (item.getLineAmount() != null) {
                sum = sum.add(item.getLineAmount());
                counted++;
            }
        }
        if (counted > 0) {
            sum = sum.setScale(2, RoundingMode.HALF_UP);
            BigDecimal statedSubtotal = inv.getSubtotal().setScale(2, RoundingMode.HALF_UP);
            BigDecimal diff = statedSubtotal.subtract(sum).abs();
            if (diff.compareTo(MONEY_TOLERANCE) > 0) {
                findings.add(finding(
                        "SUBTOTAL_LINE_SUM_MISMATCH", "ERROR", "subtotal",
                        statedSubtotal.toPlainString(), sum.toPlainString(),
                        "Line items sum to " + sum.toPlainString() + ", but stated Subtotal is " + statedSubtotal.toPlainString()
                                + " (difference: " + diff.toPlainString() + ").",
                        "Subtotal mismatch against line items requires human review."
                ));
            }
        }
    }

    private void checkGrandTotalReconciliation(Invoice inv, List<ValidationFinding> findings) {
        if (inv.getSubtotal() == null || inv.getTotalAmount() == null) {
            return;
        }
        BigDecimal subtotal = inv.getSubtotal().setScale(2, RoundingMode.HALF_UP);
        BigDecimal tax = inv.getTaxAmount() != null ? inv.getTaxAmount().setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO;
        BigDecimal discount = inv.getDiscountAmount() != null ? inv.getDiscountAmount().setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO;
        BigDecimal expectedTotal = subtotal.add(tax).subtract(discount).setScale(2, RoundingMode.HALF_UP);
        BigDecimal statedTotal = inv.getTotalAmount().setScale(2, RoundingMode.HALF_UP);

        BigDecimal diff = statedTotal.subtract(expectedTotal).abs();
        if (diff.compareTo(MONEY_TOLERANCE) > 0) {
            findings.add(finding(
                    "GRAND_TOTAL_MISMATCH", "ERROR", "total_amount",
                    statedTotal.toPlainString(), expectedTotal.toPlainString(),
                    "Subtotal (" + subtotal.toPlainString() + ") + Tax (" + tax.toPlainString() + ") - Discount (" + discount.toPlainString()
                            + ") equals " + expectedTotal.toPlainString() + ", but stated Total Amount is " + statedTotal.toPlainString()
                            + " (difference: " + diff.toPlainString() + ").",
                    "Total due discrepancy against subtotal/tax/discount requires human review."
            ));
        }

        if (inv.getTaxRate() != null && inv.getTaxAmount() != null && subtotal.compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal expectedTax = subtotal.multiply(inv.getTaxRate())
                    .divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
            BigDecimal taxDiff = tax.subtract(expectedTax).abs();
            if (taxDiff.compareTo(new BigDecimal("0.05")) > 0) {
                findings.add(finding(
                        "TAX_RATE_AMOUNT_MISMATCH", "WARNING", "tax_amount",
                        tax.toPlainString(), expectedTax.toPlainString(),
                        "Stated tax rate of " + inv.getTaxRate().stripTrailingZeros().toPlainString() + "% on subtotal "
                                + subtotal.toPlainString() + " equals " + expectedTax.toPlainString()
                                + ", but stated tax amount is " + tax.toPlainString() + ".",
                        "Tax rate and tax amount mismatch requires human review."
                ));
            }
        }
    }

    private void checkSuspiciousTotals(Invoice inv, List<ValidationFinding> findings) {
        BigDecimal total = inv.getTotalAmount();
        if (total == null) {
            return;
        }
        if (total.compareTo(BigDecimal.ZERO) <= 0) {
            findings.add(finding(
                    "ZERO_OR_NEGATIVE_TOTAL", "ERROR", "total_amount",
                    total.toPlainString(), "Positive amount > 0.00",
                    "Invoice total amount is " + total.toPlainString() + ".",
                    "Non-positive totals require human review before payment."
            ));
        } else if (total.compareTo(HIGH_AMOUNT_THRESHOLD) > 0) {
            findings.add(finding(
                    "SUSPICIOUSLY_HIGH_TOTAL", "WARNING", "total_amount",
                    total.toPlainString(), "<= " + HIGH_AMOUNT_THRESHOLD.toPlainString(),
                    "Invoice total (" + total.toPlainString() + ") exceeds standard review threshold (" + HIGH_AMOUNT_THRESHOLD.toPlainString() + ").",
                    "Unusually high totals require human review."
            ));
        }
    }

    private void checkInvoiceAndDueDates(Invoice inv, List<ValidationFinding> findings) {
        LocalDate invDate = inv.getInvoiceDate();
        LocalDate dueDate = inv.getDueDate();
        LocalDate today = LocalDate.now();

        if (invDate != null) {
            if (invDate.isAfter(today.plusDays(7))) {
                findings.add(finding(
                        "SUSPICIOUS_INVOICE_DATE", "WARNING", "invoice_date",
                        invDate.toString(), "On or before " + today.plusDays(7),
                        "Invoice date (" + invDate + ") is in the future relative to today (" + today + ").",
                        "Future-dated invoices require human review."
                ));
            } else if (invDate.isBefore(today.minusYears(2))) {
                findings.add(finding(
                        "STALE_INVOICE_DATE", "WARNING", "invoice_date",
                        invDate.toString(), "Within last 24 months",
                        "Invoice date (" + invDate + ") is more than 2 years old.",
                        "Older invoices require human review to ensure they were not already settled."
                ));
            }
        }

        if (invDate != null && dueDate != null && dueDate.isBefore(invDate)) {
            findings.add(finding(
                    "DUE_DATE_BEFORE_INVOICE_DATE", "ERROR", "due_date",
                    dueDate.toString(), "On or after " + invDate,
                    "Due date (" + dueDate + ") is earlier than the invoice issue date (" + invDate + ").",
                    "Due date earlier than invoice date requires human review."
            ));
        }
    }

    private void checkVendorAndInvoiceNumberDuplicates(Invoice inv, List<ValidationFinding> findings) {
        if (isBlank(inv.getVendorName()) || isBlank(inv.getInvoiceNumber())) {
            return;
        }
        String normVendor = normalizeVendor(inv.getVendorName());
        String trimmedInvNum = inv.getInvoiceNumber().trim();

        List<Invoice> sameNumberCandidates = invoiceRepository.findByInvoiceNumberIgnoreCaseAndIdNotOrderByIdAsc(trimmedInvNum, inv.getId());
        List<String> matchingRefs = new ArrayList<>();
        for (Invoice other : sameNumberCandidates) {
            if (!isBlank(other.getVendorName()) && normalizeVendor(other.getVendorName()).equals(normVendor)) {
                String totalStr = other.getTotalAmount() != null ? other.getTotalAmount().toPlainString() : "N/A";
                matchingRefs.add("Invoice ID #" + other.getId() + " (file: " + other.getOriginalFilename()
                        + ", total: " + totalStr + ", review: " + other.getReviewStatus() + ")");
            }
        }

        if (!matchingRefs.isEmpty()) {
            findings.add(finding(
                    "DUPLICATE_VENDOR_INVOICE_NUMBER", "ERROR", "invoice_number",
                    inv.getVendorName() + " / " + trimmedInvNum, "Unique invoice number per vendor",
                    "Matching vendor and invoice number found in " + String.join("; ", matchingRefs) + ".",
                    "Duplicate vendor invoice numbers require human review to prevent double payment."
            ));
        }
    }

    private void checkFileHashDuplicates(Invoice inv, List<ValidationFinding> findings) {
        if (isBlank(inv.getFileSha256()) || inv.getFileSha256().startsWith("0000")) {
            return;
        }
        List<Invoice> sameHashFiles = invoiceRepository.findByFileSha256AndIdNotOrderByIdAsc(inv.getFileSha256(), inv.getId());
        if (!sameHashFiles.isEmpty()) {
            List<String> refs = new ArrayList<>();
            for (Invoice other : sameHashFiles) {
                refs.add("Invoice ID #" + other.getId() + " (" + other.getOriginalFilename() + ")");
            }
            findings.add(finding(
                    "DUPLICATE_FILE_CONTENT", "WARNING", "file_sha256",
                    inv.getFileSha256().substring(0, 12) + "...", "Unique file binary hash",
                    "Identical file content (SHA-256 match) also appears in " + String.join(", ", refs) + ".",
                    "Identical file content requires verification."
            ));
        }
    }

    private void checkExtractionUncertaintyAndConflicts(
            List<String> uncertainOrConflictingNotes,
            List<ValidationFinding> findings
    ) {
        if (uncertainOrConflictingNotes != null) {
            for (String note : uncertainOrConflictingNotes) {
                if (note != null && !note.isBlank()) {
                    String lower = note.toLowerCase(Locale.ROOT);
                    if (lower.contains("currency inferred as inr")) {
                        continue;
                    }
                    if (lower.contains("numeric date") && lower.contains("parsed with standard fallback")) {
                        continue;
                    }
                    findings.add(finding(
                            "CONFLICTING_OR_UNCERTAIN_FIELD", "WARNING", "extracted_fields",
                            note, "Clear unambiguous field value",
                            "Uncertain or conflicting extraction detail: " + note,
                            "Uncertain or conflicting values require human review."
                    ));
                }
            }
        }
    }

    private ValidationFinding finding(
            String ruleCode,
            String severity,
            String fieldName,
            String foundValue,
            String expectedValue,
            String whatWasFound,
            String whyItMatters
    ) {
        ValidationFinding f = new ValidationFinding();
        f.setRuleCode(ruleCode);
        f.setSeverity(severity);
        f.setFieldName(fieldName);
        f.setFoundValue(foundValue);
        f.setExpectedValue(expectedValue);
        f.setWhatWasFound(whatWasFound);
        f.setWhyItMatters(whyItMatters);
        f.setHumanReviewRequired(true);
        return f;
    }

    private ValidationSummary buildSummary(Invoice inv, List<ValidationFinding> findings) {
        ValidationSummary summary = new ValidationSummary();
        summary.setInvoiceId(inv.getId());
        summary.setProcessingStatus(inv.getProcessingStatus());
        summary.setValidationOutcome(inv.getValidationOutcome());
        summary.setOutcomeLabel(toHumanOutcomeLabel(inv.getValidationOutcome()));
        summary.setReviewStatus(inv.getReviewStatus());
        summary.setPaymentStatus(inv.getPaymentStatus());
        summary.setHumanReviewRequired(!"NO_ISSUES_DETECTED".equals(inv.getValidationOutcome()));
        summary.setIssues(findings);
        return summary;
    }

    public static String toHumanOutcomeLabel(String outcome) {
        if ("NO_ISSUES_DETECTED".equals(outcome)) {
            return "No issues detected";
        }
        if ("NEEDS_HUMAN_REVIEW".equals(outcome)) {
            return "Needs human review";
        }
        if ("INVALID_DOCUMENT".equals(outcome) || "FAILED".equals(outcome)) {
            return "Invalid document";
        }
        return "Needs human review";
    }

    public static String normalizeVendor(String raw) {
        if (raw == null) return "";
        return raw.toLowerCase(Locale.ROOT)
                .replaceAll("\\b(pvt|ltd|limited|inc|incorporated|llc|co|corp|corporation|llp|plc)\\b", "")
                .replaceAll("[^a-z0-9]", "");
    }

    private static boolean isBlankStatic(String s) {
        return s == null || s.trim().isEmpty();
    }

    private boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}