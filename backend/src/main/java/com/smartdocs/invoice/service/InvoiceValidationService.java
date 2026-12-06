package com.smartdocs.invoice.service;

import com.smartdocs.invoice.entity.Invoice;
import com.smartdocs.invoice.entity.InvoiceLineItem;
import com.smartdocs.invoice.entity.ValidationIssue;
import com.smartdocs.invoice.repository.InvoiceLineItemRepository;
import com.smartdocs.invoice.repository.InvoiceRepository;
import com.smartdocs.invoice.repository.ValidationIssueRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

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

    @Transactional
    public ValidationSummary validateAndPersist(Long invoiceId, List<String> uncertainOrConflictingNotes) {
        Invoice invoice = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new IllegalArgumentException("Invoice not found: " + invoiceId));

        List<InvoiceLineItem> lineItems = lineItemRepository.findByInvoiceIdOrderByLineNumberAsc(invoiceId);
        List<ValidationFinding> findings = new ArrayList<>();

        // Rule 1: Missing required fields (vendor_name, invoice_number, invoice_date, currency, total_amount)
        checkMissingRequiredFields(invoice, findings);

        // Rule 2: Line-item amounts that do not match quantity x unit price (+/- 0.02 tolerance)
        checkLineItemArithmetic(lineItems, findings);

        // Rule 3: Line-item totals that do not match stated subtotal (+/- 0.02 tolerance)
        checkLineItemsMatchSubtotal(invoice, lineItems, findings);

        // Rule 4: Subtotal, tax, discount, and total reconciliation (+/- 0.02 tolerance)
        checkGrandTotalReconciliation(invoice, findings);

        // Rule 5: Zero, negative, or suspiciously large invoice totals
        checkSuspiciousTotals(invoice, findings);

        // Rule 6: Invalid or unusual invoice and due dates
        checkInvoiceAndDueDates(invoice, findings);

        // Rule 7: Possible duplicates based on normalized vendor name + invoice number (never amount alone)
        checkVendorAndInvoiceNumberDuplicates(invoice, findings);

        // Rule 8: Possible duplicate files (identical SHA-256 content fingerprint across invoices/batches)
        checkFileHashDuplicates(invoice, findings);

        // Rule 9 & 10: Uncertain/unreadable fields and conflicting values detected during extraction
        checkExtractionUncertaintyAndConflicts(invoice, uncertainOrConflictingNotes, findings);

        // Persist fresh validation_issues rows deterministically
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

        // Never mark an invoice "Approved" or "Safe to Pay" and never mark payment confirmed
        boolean hasIssues = !findings.isEmpty();
        String outcome = hasIssues ? "NEEDS_HUMAN_REVIEW" : "NO_ISSUES_DETECTED";
        invoice.setProcessingStatus("COMPLETED");
        invoice.setValidationOutcome(outcome);
        if (invoice.getReviewStatus() == null || invoice.getReviewStatus().isBlank()) {
            invoice.setReviewStatus("NOT_REVIEWED");
        }
        if (invoice.getPaymentStatus() == null || invoice.getPaymentStatus().isBlank()) {
            invoice.setPaymentStatus("EXTERNAL_NOT_CONNECTED");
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
                    "Vendor or supplier name is missing from the extracted invoice fields.",
                    "Paying an invoice without a verified supplier identity risks misdirected funds or unauthorized billing."
            ));
        }
        if (isBlank(inv.getInvoiceNumber())) {
            findings.add(finding(
                    "MISSING_REQUIRED_FIELD", "ERROR", "invoice_number",
                    "MISSING", "Unique supplier invoice number",
                    "Invoice number is missing or could not be read from the document.",
                    "Without an invoice number, duplicate submissions cannot be reliably matched against prior payments."
            ));
        }
        if (inv.getInvoiceDate() == null) {
            findings.add(finding(
                    "MISSING_REQUIRED_FIELD", "ERROR", "invoice_date",
                    "MISSING", "Valid invoice issue date (YYYY-MM-DD)",
                    "Invoice date is missing or unreadable.",
                    "Invoice date is required to verify billing period validity, payment terms, and aging."
            ));
        }
        if (isBlank(inv.getCurrency())) {
            findings.add(finding(
                    "MISSING_REQUIRED_FIELD", "WARNING", "currency",
                    "MISSING", "ISO currency code (e.g., USD, INR, EUR)",
                    "Currency symbol or code is missing or ambiguous.",
                    "Disbursing the numeric amount in the wrong currency can cause major overpayment or underpayment."
            ));
        }
        if (inv.getTotalAmount() == null) {
            findings.add(finding(
                    "MISSING_REQUIRED_FIELD", "ERROR", "total_amount",
                    "MISSING", "Numeric total amount due",
                    "Total amount due is missing or unreadable.",
                    "Cannot verify payment liability when no final total amount was extracted."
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
                            "Line-item arithmetic errors directly inflate or distort the invoice subtotal before tax."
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
                        "A subtotal that disagrees with itemized charges indicates either an unitemized surcharge or an addition error."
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
                    "Paying the stated total without reconciling tax and discount math risks overpaying the vendor."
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
                        "Mismatched tax percentages can indicate misapplied GST/VAT brackets or manual rounding alterations."
                ));
            }
        }
    }

    private void checkSuspiciousTotals(Invoice inv, List<ValidationFinding> findings) {
        BigDecimal total = inv.getTotalAmount();
        if (total == null) {
            return;
        }
        if (total.compareTo(BigDecimal.ZERO) == 0) {
            findings.add(finding(
                    "ZERO_OR_NEGATIVE_TOTAL", "ERROR", "total_amount",
                    total.toPlainString(), "Positive amount > 0.00",
                    "Invoice total amount is 0.00.",
                    "Zero-dollar invoices should not enter standard payment handoff without confirming whether it is a zero-balance statement."
            ));
        } else if (total.compareTo(BigDecimal.ZERO) < 0) {
            findings.add(finding(
                    "ZERO_OR_NEGATIVE_TOTAL", "ERROR", "total_amount",
                    total.toPlainString(), "Positive amount > 0.00",
                    "Invoice total amount is negative (" + total.toPlainString() + ").",
                    "Negative totals typically represent credit memos or refunds and must not be processed as outgoing vendor payments."
            ));
        } else if (total.compareTo(HIGH_AMOUNT_THRESHOLD) > 0) {
            findings.add(finding(
                    "SUSPICIOUSLY_HIGH_TOTAL", "WARNING", "total_amount",
                    total.toPlainString(), "<= " + HIGH_AMOUNT_THRESHOLD.toPlainString(),
                    "Invoice total (" + total.toPlainString() + ") exceeds the standard single-invoice review threshold (" + HIGH_AMOUNT_THRESHOLD.toPlainString() + ").",
                    "Unusually high totals require secondary human verification to rule out decimal-point OCR misreads."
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
                        "Future-dated invoices may reflect OCR date transposition (MM/DD vs DD/MM) or premature billing."
                ));
            } else if (invDate.isBefore(today.minusYears(2))) {
                findings.add(finding(
                        "STALE_INVOICE_DATE", "WARNING", "invoice_date",
                        invDate.toString(), "Within last 24 months",
                        "Invoice date (" + invDate + ") is more than 2 years old.",
                        "Stale invoices carry high risk of having already been settled in an earlier accounting cycle."
                ));
            }
        }

        if (invDate != null && dueDate != null && dueDate.isBefore(invDate)) {
            findings.add(finding(
                    "DUE_DATE_BEFORE_INVOICE_DATE", "ERROR", "due_date",
                    dueDate.toString(), "On or after " + invDate,
                    "Due date (" + dueDate + ") is earlier than the invoice issue date (" + invDate + ").",
                    "An inverted due date signals either a document typo or misread date fields."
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
                        + ", batch: " + (other.getBatch() != null ? other.getBatch().getId() : "N/A")
                        + ", total: " + totalStr + ", review: " + other.getReviewStatus() + ")");
            }
        }

        if (!matchingRefs.isEmpty()) {
            findings.add(finding(
                    "DUPLICATE_VENDOR_INVOICE_NUMBER", "ERROR", "invoice_number",
                    inv.getVendorName() + " / " + trimmedInvNum, "Unique invoice number per vendor",
                    "Possible duplicate invoice: Vendor \"" + inv.getVendorName() + "\" with invoice number \"" + trimmedInvNum
                            + "\" already exists in " + String.join("; ", matchingRefs) + ".",
                    "Paying the same vendor invoice number twice is one of the most common causes of duplicate disbursement."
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
                refs.add("Invoice ID #" + other.getId() + " (" + other.getOriginalFilename()
                        + " in Batch #" + (other.getBatch() != null ? other.getBatch().getId() : "N/A") + ")");
            }
            findings.add(finding(
                    "DUPLICATE_FILE_CONTENT", "WARNING", "file_sha256",
                    inv.getFileSha256().substring(0, 12) + "...", "Unique file binary hash",
                    "Identical file content (SHA-256 match) was previously uploaded as " + String.join(", ", refs) + ".",
                    "The exact same PDF or scan file was submitted across batches; verify whether this is an accidental re-upload."
            ));
        }
    }

    private void checkExtractionUncertaintyAndConflicts(
            Invoice inv,
            List<String> uncertainOrConflictingNotes,
            List<ValidationFinding> findings
    ) {
        if (uncertainOrConflictingNotes != null) {
            for (String note : uncertainOrConflictingNotes) {
                if (note != null && !note.isBlank()) {
                    findings.add(finding(
                            "CONFLICTING_OR_UNCERTAIN_FIELD", "WARNING", "extracted_fields",
                            note, "Single unambiguous value per field",
                            "Extraction conflict or uncertainty detected: " + note,
                            "Conflicting numbers, invoice IDs, or currencies within one document require human inspection before handoff."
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
        summary.setHumanReviewRequired(true);
        summary.setIssues(findings);
        return summary;
    }

    public static String toHumanOutcomeLabel(String outcome) {
        if ("NO_ISSUES_DETECTED".equals(outcome)) {
            return "No issues detected \u2014 ready for human review";
        }
        if ("NEEDS_HUMAN_REVIEW".equals(outcome)) {
            return "Needs human review";
        }
        if ("FAILED".equals(outcome)) {
            return "Processing failed";
        }
        return "Pending validation";
    }

    private String normalizeVendor(String raw) {
        return raw.toLowerCase(Locale.ROOT)
                .replaceAll("\\b(pvt|ltd|limited|inc|incorporated|llc|co|corp|corporation|llp|plc)\\b", "")
                .replaceAll("[^a-z0-9]", "");
    }

    private boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}