# Product Scope — The Invoice That Almost Got Paid

## 1. Problem Statement & Target Users
- **The Problem:** Accounts payable and operations employees receive large volumes of vendor invoices as digital PDFs and scanned images. Manually verifying line-item math, tax totals, missing purchase orders, suspicious dates, and duplicate submissions across hundreds of files is slow and error-prone. A single missed calculation error or duplicate invoice can cause an erroneous payment.
- **Who Uses It:** Non-technical internal finance, operations, and administrative staff at SmartDocs who review incoming vendor invoices before handing verified records over to a separate payment system.
- **System Boundary (Non-Negotiable):**
  - This application **does not execute payments**, connect to bank accounts, or disburse funds.
  - This application **never marks an invoice "Approved" or "Safe to Pay"** automatically. Passing automated validation only produces the outcome **`No issues detected — ready for human review`**. A human employee must inspect the findings and record the final review decision.
  - **Review Status vs. Payment Status:** Review status (`Not Reviewed`, `In Review`, `Cleared for Payment Handoff`, `Rejected / Held`, `Escalated`) tracks internal verification inside this tool. Payment status (`Unpaid / External`, `Unknown — No Payment System Connected`) is kept strictly separate because payment execution happens in an external ERP/accounting tool not integrated here.

---

## 2. Feature Prioritization

### Essential Features (Core MVP — Must Work End-to-End)
1. **Bulk Multi-File Upload (200–300 Files in One Action):**
   - Select or drag-and-drop 1 to 300 files (`.pdf`, `.png`, `.jpg`, `.jpeg`) in a single action.
   - Enforce clear file-type and file-size limits (e.g., max 10 MB per file, max 300 files per batch) on both frontend and backend.
   - Generate a SHA-256 file fingerprint on upload to prevent accidental duplicate submission of the exact same file within the same batch and flag cross-batch file duplicates.
2. **Non-Blocking Controlled Batch Processing:**
   - Persist batch and file metadata immediately on upload and process files asynchronously in controlled worker batches (e.g., 3–5 concurrent workers) so the browser UI never freezes and external APIs are not overwhelmed.
   - Per-file lifecycle states: `QUEUED`, `UPLOADING`, `PROCESSING`, `COMPLETED` (sub-outcomes: `No issues detected — ready for human review` or `Needs human review`), and `FAILED`.
   - Live progress counters showing total selected, uploaded, processed, needs review, failed, and remaining, plus honest time expectations for large batches.
   - Fault isolation: one corrupt or unreadable file fails gracefully with a clear error reason while the remaining batch continues uninterrupted.
   - One-click retry for individual failed files (or all failed files in a batch) without reprocessing already-completed invoices.
3. **Structured Invoice Extraction (Digital PDF + Scanned Image OCR):**
   - Extract: Vendor/supplier name, Invoice number, Invoice date, Due date, Currency, Purchase order (PO) number, Bill-to details, Ship-to details, Line items (description, quantity, unit price, line-item amount), Subtotal, Tax amount & tax rate, Discount, and Total amount due.
   - Never fabricate missing or blurry values: mark unreadable or low-confidence fields explicitly as `MISSING` or `UNCERTAIN` and route the invoice to `Needs human review`.
4. **Deterministic Backend Arithmetic & Rule-Based Validation (10 Core Checks):**
   - Run all math and business rule checks in pure Java backend code (never relying on an LLM for arithmetic):
     1. Missing required fields (vendor name, invoice number, invoice date, total amount, or currency).
     2. Line-item math mismatch (`quantity × unit_price != line_amount`, allowing ±0.02 rounding tolerance).
     3. Line-item sum mismatch (`sum(line_amounts) != subtotal`).
     4. Grand total reconciliation mismatch (`subtotal + tax - discount != total_amount`).
     5. Zero, negative, or unusually high/suspicious invoice total.
     6. Invalid, unparseable, future-anomalous, or inverted dates (`due_date < invoice_date` or unusually stale invoice dates).
     7. Business duplicate detection (same normalized vendor name + same invoice number already exists in database).
     8. Exact file duplicate detection (identical SHA-256 content hash already uploaded).
     9. Low-confidence OCR/AI extraction or unreadable required sections.
     10. Conflicting values detected on the same invoice (e.g., two different totals or mismatched currency symbols).
   - Every flagged issue displays **What was found** and **Why it matters** in plain language.
5. **Employee Review Workspace & Audit Trail:**
   - Dashboard summary cards (Total, Processing, Needs Review, No Issues Detected, Failed).
   - Searchable, filterable invoice ledger (filter by status, vendor, date range, and amount).
   - Detailed invoice view showing extracted fields, line items, validation alerts, original vs. edited values, and a human review decision recorder (decision + reviewer name + mandatory notes when overriding warnings).

### Important Features (High-Value Polish)
1. **Before/After Edit Tracking:** When an employee corrects a misread field (e.g., fixing an OCR typo in an invoice number or unit price), preserve the original extracted value alongside the human-corrected value and re-run backend validation rules automatically.
2. **Offline / Fallback Extraction Mode:** If the Gemini API key is missing, rate-limited (HTTP 429), or unreachable, seamlessly fall back to deterministic regex/rule-based text parsing and clearly label the extraction source (`GEMINI_AI` vs. `RULE_FALLBACK`).
3. **Batch History & Filtering:** Filter the invoice table by upload batch ID so an employee uploading 250 invoices can isolate today's batch immediately.

### Optional Features (If Time Permits)
1. **CSV Export of Reviewed Batch:** Download a clean CSV summary of human-verified invoices ready for manual import into an external accounting system.
2. **Raw Extracted Text Drawer:** Collapsible side panel showing the raw PDF/OCR text so a reviewer can verify why a field was flagged without leaving the screen.

---

## 3. What Makes This Project Distinctive
1. **"Catch Explanation" Cards (What Was Found + Why It Matters):** Instead of cryptic error codes like `ERR_SUM_02`, every issue explains the exact numbers found (e.g., *"Line items sum to $1,420.00, but stated Subtotal is $1,520.00 — a $100.00 overcharge"*) and the financial risk before payment.
2. **Re-Validation on Human Edit:** When an employee edits an extracted number or date, the backend immediately re-runs all 10 validation rules so the employee sees in real time whether their correction resolves the discrepancy or uncovers another issue.
3. **Side-by-Side Duplicate Comparison:** When a duplicate invoice number or file hash is detected, the detail screen links directly to the earlier matching invoice (showing its upload date, amount, and review status) so the employee can tell an accidental re-send apart from a legitimate split billing.
4. **Honest Confidence & Provenance Badges:** Every invoice shows whether it was read via digital PDF text or Tesseract OCR, and whether fields came from Gemini AI or the deterministic fallback parser—eliminating "black box" AI guesses.

---

## 4. Assumptions & Open Questions

### Assumptions Made
1. **Single-Organization Scope:** The tool runs as an internal workstation app for SmartDocs employees; full SSO/OAuth authentication is out of scope, though every review decision captures the reviewer's name and timestamp.
2. **File Formats & Size:** Supported formats are `.pdf`, `.png`, `.jpg`, and `.jpeg` up to 10 MB per file and 300 files per batch.
3. **Rounding Tolerance:** Monetary comparisons allow a `±0.02` tolerance to avoid false positives from per-line tax rounding.
4. **No External ERP Connection:** Because no live accounting or payment API is connected, payment status cannot be confirmed automatically and is always displayed as external/unverified.

### Questions Asked & Unresolved Questions for SmartDocs
1. **Currency & Tax Rules:** Should multi-currency batches normalize totals to a single reporting currency on the dashboard, or keep each invoice strictly in its native currency?
2. **Duplicate Override Policy:** If an invoice matches an existing vendor + invoice number, should the UI require a supervisor note before allowing `Cleared for Payment Handoff`?
3. **Document Retention:** How many days should uploaded raw invoice files remain on local server disk after human review is completed?
4. **PO Master List:** Does SmartDocs have an existing Purchase Order CSV/database export that future versions should cross-check PO numbers against?
