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