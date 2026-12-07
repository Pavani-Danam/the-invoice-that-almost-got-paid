# Verification Log — The Invoice That Almost Got Paid

## Step 4 — Backend & MySQL Foundation (2026-12-06)
- Created MySQL database `smartdocs_invoices` from `database/schema.sql` with 5 tables: `upload_batches`, `invoices`, `invoice_line_items`, `validation_issues`, `review_decisions`.
- Verified `GET http://localhost:8080/api/health` returned HTTP 200 with `{"status":"UP","database":"smartdocs_invoices","databaseConnected":true}`.
- Commit: `2a1d2d1`.

## Step 5 — Single & Bulk Invoice Upload, Batch Tracking, and Retry Foundation (2026-12-06)
### Endpoints Implemented
- `POST /api/batches` — creates a batch record and returns `batchId`.
- `POST /api/batches/{batchId}/files` — validates extension/MIME (`pdf`, `png`, `jpg`, `jpeg`), file size (`<= 10 MB`), max batch capacity (`300`), and duplicate SHA-256 hashes within the same batch; saves valid files to private storage (`backend/uploads/batch-{id}/{uuid}.{ext}`); enqueues asynchronous processing (`FixedThreadPool(4)`).
- `POST /api/invoices/upload` — convenience single-file upload creating a batch of 1 and returning batch + per-file tracking state.
- `GET /api/batches/{batchId}` — returns live batch counters (`selectedCount`, `uploadedCount`, `queuedCount`, `processingCount`, `storedForExtractionCount`, `failedCount`, `remainingCount`) and per-file statuses.
- `POST /api/invoices/{id}/retry` — resets a `FAILED` stored invoice to `QUEUED` and re-enqueues it without creating duplicate database records.

### Automated Integration Tests (`mvn test` — `InvoiceUploadIntegrationTest`)
- Executed 7 tests against MySQL `smartdocs_invoices`:
  1. Valid single invoice upload (`POST /api/invoices/upload`) — PASSED
  2. Multiple valid files in one batch (`POST /api/batches/{batchId}/files`) — PASSED
  3. Unsupported file type rejected (`malware_or_notes.txt`) — PASSED
  4. Empty (0-byte) and oversized (>10 MB) files rejected — PASSED
  5. Mixed batch isolating invalid file failure while continuing valid file — PASSED
  6. Repeated identical file in same batch prevented via SHA-256 — PASSED
  7. Retrying a failed stored invoice (`POST /api/invoices/{id}/retry`) — PASSED
- Result: `Tests run: 7, Failures: 0, Errors: 0, Skipped: 0` (`BUILD SUCCESS`).
- Note: 200–300 file end-to-end load testing has not yet been executed and will be verified in a later step.

### Live HTTP & MySQL Verification
- Created Batch `8` (`Live-Verification-Batch`), uploaded `sample_invoice_101.pdf` + `invalid_note.txt`.
- Verified `GET /api/batches/8` transitioned `sample_invoice_101.pdf` to `STORED_FOR_EXTRACTION` (`validationOutcome: PENDING`) while recording `invalid_note.txt` as `FAILED` (`Unsupported file type`).
- Confirmed MySQL `upload_batches` (`total_files=2, uploaded_files=1, processed_files=1, failed_files=1, status=STAGED_FOR_EXTRACTION`) and `invoices` (`batch-8/eb3f87af-73a2-4af6-b506-157b4767d2d2.pdf`).

## Step 6 — Digital PDF Text Extraction & Scanned Document Tesseract OCR (2026-12-06)
### Implementation Summary
- Added Apache PDFBox `3.0.3` (`org.apache.pdfbox:pdfbox`) to `backend/pom.xml`.
- Created `DocumentTextExtractionService` to extract page-ordered text (`=== [Page X of N | Source: PDF_TEXT|TESSERACT_OCR] ===`) from digital PDFs via PDFBox and automatically fall back to Tesseract 5 OCR (`C:\Program Files\Tesseract-OCR\tesseract.exe`) for scanned PDF pages and `.png`/`.jpg`/`.jpeg` images with bounded per-page timeout (`30s`) and temp-file cleanup.
- Connected extraction to `InvoiceUploadService` background worker (`QUEUED` -> `PROCESSING` -> `TEXT_EXTRACTED` or `FAILED`), preserving original files in `backend/uploads/` and keeping `validationOutcome = PENDING` until Steps 7–8.
- Added `GET /api/invoices/{id}/text` to inspect per-file extraction status, source, character count, and stored `raw_extracted_text`.

### Automated Integration Tests (`mvn test` — `InvoiceUploadIntegrationTest`)
- Executed 7 integration tests against MySQL `smartdocs_invoices`:
  1. Digital PDF with readable text (`PDF_TEXT`, page header preserved) — PASSED
  2. Scanned invoice PNG image requiring Tesseract OCR (`TESSERACT_OCR`) — PASSED
  3. Multi-page PDF preserving `[Page 1 of 2]` and `[Page 2 of 2]` order — PASSED
  4. Empty (0-byte) and corrupted PDF files failing cleanly without crashing batch — PASSED
  5. Unsupported file type (`.txt`) rejected cleanly — PASSED
  6. Mixed batch containing both readable PDF and corrupted PDF isolating failure — PASSED
  7. Retrying a failed stored invoice (`POST /api/invoices/{id}/retry`) re-running extraction — PASSED
- Result: `Tests run: 7, Failures: 0, Errors: 0, Skipped: 0` (`BUILD SUCCESS`).

### Live HTTP, MySQL, and Website Verification
- Uploaded mixed Batch `23` (`Step6-Live-Extraction-Check`) containing `live_scan_ocr.png` + `corrupted_sample.pdf`.
- Confirmed `GET /api/invoices/32/text` returned `processingStatus: "TEXT_EXTRACTED"`, `extractionSource: "TESSERACT_OCR"`, and extracted `INVOICE: LIVE-OCR-2026`, `VENDOR: HYDERABAD TECH SUPPLIES`, `TOTAL DUE: INR 25400.00`.
- Confirmed MySQL `invoices` table stored `TEXT_EXTRACTED` + `TESSERACT_OCR` for ID `32` and `FAILED` (`PDF file is corrupted or malformed and could not be parsed.`) for ID `33`.
- Verified live website running at `http://localhost:5173/`.

## Step 7 — Structured Invoice Field Extraction with Gemini API & Rule Fallback (2026-12-06)
### Implementation Summary
- Added Gemini API configuration properties (`app.gemini.api-key`, `app.gemini.model`, `app.gemini.base-url`, `app.gemini.timeout-seconds`) to `backend/src/main/resources/application.properties` (keeping secrets out of Git and frontend code).
- Created `InvoiceLineItem` entity and `InvoiceLineItemRepository` aligned with `database/schema.sql`, and exposed structured header getters/setters on `Invoice`.
- Created `StructuredInvoiceExtractionService` supporting real Gemini `generateContent` JSON extraction (with retry/backoff on transient `429`/`5xx`) and automatic fallback to deterministic `RULE_FALLBACK` parsing when `GEMINI_API_KEY` is unconfigured, rate-limited, timed out, or returns malformed JSON.
- Recorded `missingFields` and `uncertainOrConflictingFields` without inventing values or approving invoices (`validationOutcome = PENDING`, `reviewStatus = NOT_REVIEWED`).
- Added `GET /api/invoices/{id}/extracted` endpoint for inspecting extracted header fields, line items, extraction source, missing fields, and conflicts.

### Automated Integration Tests (`mvn test` — `InvoiceUploadIntegrationTest`)
- Executed 7 integration tests against MySQL `smartdocs_invoices`:
  1. Normal invoice with all main fields (`vendor_name`, `invoice_number`, `invoice_date`, `due_date`, `currency`, `po_number`, `bill_to`, `ship_to`, `subtotal`, `tax_amount`, `tax_rate`, `discount_amount`, `total_amount`) — PASSED (`RULE_FALLBACK` when API key unset)
  2. Invoice with missing fields preserving `null`s and reporting `missingFields` — PASSED (`RULE_FALLBACK`)
  3. Invoice with multiple line items persisted in `invoice_line_items` in order — PASSED (`RULE_FALLBACK`)
  4. Multi-page invoice extracting header and line items across pages — PASSED (`RULE_FALLBACK`)
  5. Invoice with conflicting invoice numbers and currencies flagged in `uncertainOrConflictingFields` — PASSED (`RULE_FALLBACK`)
  6. Mixed batch isolating failed extraction (`broken_invoice.pdf`) while continuing valid invoice — PASSED (`RULE_FALLBACK`)
  7. Gemini HTTP `200` structured JSON response (`GEMINI_API`), HTTP `429` rate-limit fallback (`RULE_FALLBACK`), and malformed JSON fallback (`RULE_FALLBACK`) tested against local mock Gemini HTTP endpoint — PASSED
- Note on API vs Mock/Fallback usage: Real external Google Gemini cloud endpoint was not called because `GEMINI_API_KEY` is currently unset; Test 7 verified the real `HttpClient` Gemini JSON parser against a local mock HTTP server (`GEMINI_API`), and Tests 1–6 verified the deterministic `RULE_FALLBACK` parser.
- Result: `Tests run: 7, Failures: 0, Errors: 0, Skipped: 0` (`BUILD SUCCESS`).

### Live HTTP, MySQL, and Website Verification
- Uploaded scanned PNG `charminar_409.png` in Batch `Step7-Live-Structured-Check` and verified `GET /api/invoices/{id}/extracted` and MySQL `invoices` + `invoice_line_items` rows.
- Verified live website running at `http://localhost:5173/`.

## Step 8 — Deterministic Invoice Validation & Duplicate Detection (2026-12-06)
### Implementation Summary
- Created `ValidationIssue` entity and `ValidationIssueRepository` mapped to `validation_issues` in `database/schema.sql`, and added cross-invoice SHA-256 and invoice-number lookup queries to `InvoiceRepository`.
- Created `InvoiceValidationService` executing all 10 deterministic Java checks with `±0.02` monetary rounding tolerance:
  1. Missing required fields (`vendor_name`, `invoice_number`, `invoice_date`, `currency`, `total_amount`)
  2. Line-item math (`quantity × unit_price == line_amount`)
  3. Line-item sum reconciliation (`sum(line_amounts) == subtotal`)
  4. Grand total reconciliation (`subtotal + tax - discount == total_amount`) & tax rate consistency
  5. Zero, negative, or suspiciously high invoice totals
  6. Future-anomalous, stale (>2 years), or inverted dates (`due_date < invoice_date`)
  7. Duplicate vendor + invoice number detection (referencing prior invoice ID, filename, batch, total, and review status without matching on amount alone or deleting records)
  8. Duplicate file SHA-256 content hash detection across batches
  9. Missing/unreadable extraction indicators
  10. Conflicting extracted values (multiple invoice numbers, currencies, or totals)
- Connected `InvoiceValidationService` to `InvoiceUploadService` worker pipeline (`COMPLETED` with `NO_ISSUES_DETECTED` or `NEEDS_HUMAN_REVIEW`), keeping `reviewStatus = NOT_REVIEWED` and `paymentStatus = EXTERNAL_NOT_CONNECTED` (never auto-approving or marking paid).
- Exposed `GET /api/invoices/{id}/validation` and `POST /api/invoices/{id}/revalidate` on `InvoiceController`.

### Automated Integration Tests (`mvn test` — `InvoiceUploadIntegrationTest`)
- Executed 10 integration tests against MySQL `smartdocs_invoices`:
  1. Valid invoice with matching arithmetic (`NO_ISSUES_DETECTED`, `"No issues detected — ready for human review"`) — PASSED
  2. Incorrect line-item calculation (`LINE_ITEM_MATH_MISMATCH`) — PASSED
  3. Subtotal and grand total mismatch (`SUBTOTAL_LINE_SUM_MISMATCH`, `GRAND_TOTAL_MISMATCH`) — PASSED
  4. Missing required field (`MISSING_REQUIRED_FIELD`) — PASSED
  5. Zero or negative total (`ZERO_OR_NEGATIVE_TOTAL`) — PASSED
  6. Inverted due date before invoice date (`DUE_DATE_BEFORE_INVOICE_DATE`) — PASSED
  7. Duplicate vendor + invoice number (`DUPLICATE_VENDOR_INVOICE_NUMBER` preserving both records) — PASSED
  8. Two different invoices with identical `$1,250.00` amount not falsely flagged as duplicates — PASSED
  9. Conflicting extracted fields (`CONFLICTING_OR_UNCERTAIN_FIELD`) — PASSED
  10. Mixed batch containing both valid (`NO_ISSUES_DETECTED`) and flagged (`NEEDS_HUMAN_REVIEW`) invoices completing independently — PASSED
- Result: `Tests run: 10, Failures: 0, Errors: 0, Skipped: 0` (`BUILD SUCCESS`).

### Live HTTP, MySQL, and Website Verification
- Uploaded mixed Batch `Step8-Live-Validation-Check` (`golconda_valid_701.png` + `sfn_overcharge_882.png`), verified `GET /api/invoices/{id}/validation` responses and MySQL `invoices` + `validation_issues` rows, and confirmed the live website at `http://localhost:5173/`.

## Step 9 — Connect React Frontend to Live Spring Boot Backend (2026-12-06)
### Implementation & Integration Summary
- Added `GET /api/invoices` (with optional `batchId` query filter) in `InvoiceController` backed by `InvoiceUploadService.getAllInvoices(...)` and `InvoiceRepository.findAllByOrderByIdDesc()`.
- Configured `VITE_API_BASE_URL` via `frontend/.env.example` (defaulting to `http://localhost:8080` for local development with no hardcoded production URLs or secrets).
- Connected `frontend/src/App.jsx` to live endpoints (`GET /api/invoices`, `POST /api/batches`, `POST /api/batches/{batchId}/files`, `GET /api/batches/{batchId}`, `GET /api/invoices/{id}/extracted`, `POST /api/invoices/{id}/retry`) with chunked 25-file uploads for multi-file and 200–300 file selections, polling status updates, search/outcome/currency/vendor/date filtering, and a separate `Sample Preview` toggle.
- Preserved separation between processing status, review status, and `External — Not Connected` payment status without auto-approval or payment execution.

### Build & Live Verification
- Frontend production build (`npm run build` in `frontend/`) succeeded cleanly.
- Verified live `/api/invoices` connectivity, 200-file chunked batch upload and worker processing, and UI rendering at `http://localhost:5173/`.

### Step 9 Integration Findings & Fix (2026-12-06)
- Verified 200-file chunked batch upload (Batch #122) in 25-file chunks: processed 200/200 (emaining=0) in 31.8s without freezing or dropping files.
- Caught and fixed HTTP 500 on GET /api/invoices by sorting indAll() results by invoice.id descending in InvoiceUploadService.getAllInvoices(...) instead of relying on derived query ordering; restart backend in Terminal 1 to load the updated build.
## Step 10 — Invoice Detail & Human-Review Workflow (2026-12-06)
- Added `ReviewDecision` entity and `ReviewDecisionRepository` (`review_decisions` table).
- Added `PUT /api/invoices/{id}` for saving edited extracted fields and line items with deterministic backend recalculation and re-validation.
- Added `POST /api/invoices/{id}/review` for recording reviewer decisions (`CLEARED_FOR_HANDOFF`, `HELD_FOR_REVIEW`, `REJECTED`), requiring a non-empty reviewer name and notes on hold/reject, while keeping `paymentStatus` fixed as `EXTERNAL_NOT_CONNECTED` and never executing payments.
- Upgraded `frontend/src/App.jsx` detail workbench to display extracted fields, missing/uncertain notes, line items (with add/remove line support), validation findings, field editing/re-validation, and human-review decision recording without losing unsaved edits on error.
- Verified backend compilation (`mvn test-compile` -> `BUILD SUCCESS`), frontend build (`npm run build`), `GET /api/invoices/141/extracted` (`HTTP 200`), invalid field/reviewer inputs (`HTTP 400`), and `POST /api/invoices/141/review` (`HTTP 200`, `reviewStatus: HELD_FOR_REVIEW`, `paymentStatus: EXTERNAL_NOT_CONNECTED`).
## Step 11 Completion (2026-12-07)
- Backend tests: 10/10 passed (mvn test).
- Frontend production build: passed (npm run build).
- Batch & edge-case checks (Batch #153): 225 files settled with 222 COMPLETED and 3 FAILED (0-byte file, corrupt PDF, unsupported .txt), SHA-256 duplicate flag verified, and arithmetic mismatch routed to NEEDS_HUMAN_REVIEW.
- README.md populated.


## Step 17 — Bulk-Upload Performance and Recovery Verification (2026-12-07)

### Test Setup & Scope
- **Automated backend integration tests:** `BulkUploadPerformanceRecoveryTest` (`SpringBootTest` + `MockMvc` + MySQL `smartdocs_invoices` + isolated temp upload folder) using fictional digital PDFs and a simulated corrupt PDF file; tested small (`11` files), medium (`60` files in chunks of `25`), and large (`240` files in chunks of `25`) batches.
- **Code & UI inspection:** Reviewed `BatchUploadController.java`, `InvoiceUploadService.java`, `InvoiceController.java`, `application.properties`, and `frontend/src/App.jsx` (`MAX_BATCH_FILES = 300`, `UPLOAD_CHUNK_SIZE = 25`, `4`-thread worker pool, `if (isUploading) return` duplicate-submission guard, per-file `POST /api/invoices/{id}/retry`, and `GET /api/batches/{id}` + `GET /api/invoices` polling/refresh).

### Measured Automated Test Results
- **Small batch (`11` files: `10` fictional PDFs + `1` corrupt file) + single-invoice retry:** Passed (`2.55 s` measured test duration). Valid files completed independently (`paymentStatus = EXTERNAL_NOT_CONNECTED`), corrupt file isolated as `FAILED`, and retrying the single failed invoice ID brought it to `COMPLETED` without reprocessing sibling files.
- **Medium batch (`60` fictional PDFs across `25`-file chunks):** Passed (`2.86 s` measured test duration; `60` completed, `0` failed).
- **Large batch (`240` fictional PDFs across `25`-file chunks):** Passed (`8.66 s` measured test duration; `240` completed, `0` failed, `0` unfinished).
- **Full `BulkUploadPerformanceRecoveryTest` run:** `Tests run: 3, Failures: 0, Errors: 0, Skipped: 0` (`BUILD SUCCESS` in `36.195 s`, including ~11.6s Spring Boot test context startup).

### Manual & Environment Limitations
- **Not manually re-exercised in a live browser during this turn:** Multi-file OS file picker selection, mid-upload duplicate click behavior in the DOM, page reload (`F5`) persistence against the live UI ledger, and narrow/mobile viewport responsiveness were inspected via code/previous logs rather than a fresh browser session in this turn.
- **Workload & environment constraints:** Measured batch times reflect synthetic digital PDFs processed locally with the `4`-thread worker pool and MySQL on this workstation; scanned image OCR via Tesseract, large binary files up to the `10 MB`/file (`300 MB`/chunked request) ceiling, or unmounted/ephemeral container disk storage may take longer or face different resource constraints.