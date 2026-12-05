# System Architecture — The Invoice That Almost Got Paid

## 1. High-Level Architecture Overview
The system follows a clean three-tier architecture with local file storage and asynchronous batch workers—avoiding heavy external infrastructure (no Kafka, Redis, or Kubernetes required) while handling 200–300 files reliably:

- **React Frontend (Port 5173):** Bulk drag-and-drop (up to 300 files), live batch progress monitor, dashboard metrics, searchable/filterable ledger table, and human review workbench. Communicates via REST API (JSON & `multipart/form-data`).
- **Java Spring Boot Backend (Port 8080):**
  - *Upload Controller:* Validates file types/sizes, saves files with safe UUID filenames, and computes SHA-256 hashes.
  - *Batch Worker Pool (`ExecutorService`, 4 threads):* Processes queued files in controlled waves so the UI never freezes.
  - *Document Reader:* Extracts digital PDF text via Apache PDFBox and scanned image/PDF text via Tesseract OCR (Tess4J).
  - *Structured Extractor:* Uses Google Gemini API to map raw text into JSON fields, with an automatic deterministic regex fallback if the API is unavailable or rate-limited.
  - *Math & Rule Validation Engine:* Runs 10 pure-Java arithmetic, date, missing-field, and duplicate checks.
- **MySQL Database (Port 3306):** Persists `upload_batches`, `invoices`, `invoice_line_items`, `validation_issues`, and `review_decisions`.

---

## 2. Component Responsibilities
1. **Frontend (`frontend/` — React):**
   - Handles multi-file selection (1 to 300 files), client-side file-type/size pre-checks, and batch upload submission.
   - Polls `GET /api/batches/{batchId}` every 2 seconds while a batch is active so progress updates smoothly without freezing the browser.
   - Renders dashboard summary cards, searchable/filterable invoice table, validation warning cards, field editor, and human review decision controls.
   - Never stores API keys or database credentials.
2. **Backend (`backend/` — Java 17+ / Spring Boot 3):**
   - Validates MIME types, extensions, and file sizes; renames stored files using safe server-generated UUIDs (never trusting client file paths).
   - Computes SHA-256 hashes to catch duplicate files immediately.
   - Processes queued files asynchronously using a bounded thread pool (`FixedThreadPool(4)`) so 300 files run steadily without exhausting memory or hitting API rate limits.
   - Executes all arithmetic, date, missing-field, and duplicate validations in deterministic Java code.
3. **Document Reading Layer (PDFBox + Tesseract OCR):**
   - First attempts direct text extraction with **Apache PDFBox** for digital PDFs.
   - If the file is an image (`.png`, `.jpg`, `.jpeg`) or a scanned PDF with near-empty text, converts pages to images and runs **Tesseract OCR (Tess4J)** to extract raw text.
4. **AI Extraction & Fallback Layer (Gemini API + Local Regex Parser):**
   - Sends extracted text (never raw secrets) to the **Gemini API** using a strict JSON schema prompt that instructs the model to return `null` when a field is missing or unclear.
   - **Resilience & Fallback:** If `GEMINI_API_KEY` is unset, or Gemini returns a timeout, quota error (`429`), or malformed JSON, the backend automatically switches to a deterministic **Rule-Based Regex Parser** and tags the invoice `extractionSource = RULE_FALLBACK`. Every invoice still gets extracted, validated, and saved.
5. **Database (`database/` — MySQL 8):**
   - Persists batches, invoices, line items, validation issues, human edits, and review decisions with relational foreign keys and indexes.

---

## 3. End-to-End Request Lifecycle

### A. Bulk Upload Flow (200–300 Files)
1. User selects 250 files in React and clicks **Upload & Verify Batch**.
2. Frontend checks file extensions/sizes and sends files in manageable chunks (e.g., 25 files per HTTP request tied to one `batchId`) so no single HTTP request times out.
3. Backend validates each file, generates a UUID filename on disk (`backend/uploads/{batchId}/{uuid}.pdf`), computes its SHA-256 hash, inserts an `invoices` row with status `QUEUED`, and immediately returns HTTP `202 Accepted` with the `batchId`.
4. Background worker threads pick up `QUEUED` invoices 4 at a time, updating status from `QUEUED` -> `PROCESSING` -> `COMPLETED` (with review outcome `NO_ISSUES_DETECTED` or `NEEDS_HUMAN_REVIEW`) or `FAILED`.
5. Frontend polls `GET /api/batches/{batchId}` to update progress bars and counters until `remaining == 0`.

### B. Single Invoice Processing Pipeline
1. **Text Extraction:** Read digital PDF text via PDFBox; if empty/scanned or image file, run Tesseract OCR. If unreadable or 0 bytes, mark `FAILED` with clear reason (`Unreadable or empty document`) and continue batch.
2. **Field Structuring:** Call Gemini API (with retry/backoff and automatic fallback to regex parser). Record `extractionSource` and any uncertain fields.
3. **Persistence of Raw Extraction:** Save header fields to `invoices` and line items to `invoice_line_items`.
4. **Deterministic Validation:** Run all 10 Java validation rules and write every finding to `validation_issues`.
5. **Outcome Assignment:**
   - If `validation_issues` has 0 errors/warnings -> `outcome = NO_ISSUES_DETECTED` (*"No issues detected — ready for human review"*).
   - If `validation_issues` has 1+ errors/warnings -> `outcome = NEEDS_HUMAN_REVIEW` (*"Needs human review"*).

---

## 4. Database Entities (MySQL Schema Overview)
1. **`upload_batches`**: Tracks each upload session (`id`, `batch_name`, `total_files`, `uploaded_files`, `processed_files`, `failed_files`, `status`, `created_at`).
2. **`invoices`**: Stores one row per uploaded file (`id`, `batch_id` FK, `original_filename`, `stored_filename`, `file_sha256`, `file_size_bytes`, `processing_status`, `validation_outcome`, `review_status`, `payment_status`, `extraction_source`, `vendor_name`, `invoice_number`, `invoice_date`, `due_date`, `currency`, `po_number`, `bill_to`, `ship_to`, `subtotal`, `tax_amount`, `tax_rate`, `discount_amount`, `total_amount`, `error_message`, `created_at`, `updated_at`).
3. **`invoice_line_items`**: Stores itemized rows per invoice (`id`, `invoice_id` FK, `line_number`, `description`, `quantity`, `unit_price`, `line_amount`).
4. **`validation_issues`**: Stores every rule violation or warning (`id`, `invoice_id` FK, `rule_code`, `severity`, `field_name`, `what_was_found`, `why_it_matters`, `created_at`).
5. **`review_decisions`**: Audit log of human actions (`id`, `invoice_id` FK, `decision`, `reviewer_name`, `notes`, `decided_at`).

---

## 5. REST API Responsibilities
| Method & Endpoint | Responsibility |
|---|---|
| `POST /api/batches` | Create a new upload batch and return its `batchId`. |
| `POST /api/batches/{batchId}/files` | Upload one or multiple invoice files into the batch, validate them, and enqueue processing. |
| `GET /api/batches/{batchId}` | Return live batch counts (`selected`, `uploaded`, `processed`, `needsReview`, `noIssues`, `failed`, `remaining`) and per-file statuses. |
| `GET /api/invoices` | List invoices with pagination, search (`q`), and filters (`status`, `outcome`, `reviewStatus`, `vendor`, `dateFrom`, `dateTo`, `minAmount`, `maxAmount`, `batchId`). |
| `GET /api/invoices/{id}` | Return full invoice details, line items, validation issues, duplicate matches, and review history. |
| `PUT /api/invoices/{id}` | Save human corrections to extracted fields/line items and immediately re-run all 10 backend validation rules. |
| `POST /api/invoices/{id}/retry` | Reset a `FAILED` invoice to `QUEUED` and re-run extraction and validation. |
| `POST /api/invoices/{id}/review` | Record a human review decision (`CLEARED_FOR_PAYMENT_HANDOFF`, `REJECTED`, `ESCALATED`) with reviewer name and notes. |
| `GET /api/dashboard/summary` | Return overall counts across all invoices (`total`, `processing`, `needsReview`, `noIssuesDetected`, `failed`). |
