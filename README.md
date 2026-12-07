# The Invoice That Almost Got Paid

Full-stack vendor invoice extraction, deterministic validation, and human-review workflow built with a Java 21 / Spring Boot 3.3.5 backend (`invoice-verification-backend`), MySQL, and a React + Vite frontend.

## System Boundary & Important Disclosures

- **Human Review Only:** This application assists human reviewers with invoice extraction and validation checks. It **does not** automatically approve invoices for payment, disburse funds, or execute payments.
- **No Connected Payment or ERP System:** Payment status is tracked separately from internal review status and reflects that no external ERP, accounting, or payment gateway integration is connected in this build.
- **Live Demo & Recording Status:** Deployment (Step 12) and the 3-5 minute demo recording (Step 13) have not yet been completed or verified at this stage.

## Architecture Overview

- **Backend (`backend/`):** Spring Boot 3.3.5 (Java 21) with Spring Data JPA and MySQL (`upload_batches`, `invoices`, `invoice_line_items`, `validation_issues`, `review_decisions`). Uses Apache PDFBox and Tesseract OCR (`DocumentTextExtractionService`), structured extraction with Gemini API + deterministic rule fallback (`StructuredInvoiceExtractionService`), 10 deterministic validation and duplicate checks (`InvoiceValidationService`), and asynchronous batch worker processing (`InvoiceUploadService`).
- **Frontend (`frontend/`):** React + Vite single-page review workspace supporting multi-file / chunked batch uploads (`UPLOAD_CHUNK_SIZE = 25`, `MAX_BATCH_FILES = 300`), batch progress polling, filtering, invoice detail inspection, inline field editing with re-validation, and human-review decision recording.
- **Documentation & Schema:** `docs/product-scope.md` (including assumptions and open questions), `docs/architecture.md`, `docs/design-system.md`, `docs/verification-log.md`, `database/schema.sql`, and `backend/schema_only.sql`.

## Local Setup on Windows (PowerShell)

1. **Prerequisites:** Install **Java 21**, **Apache Maven**, **Node.js (LTS)**, **MySQL 8.0**, and **Tesseract OCR** (if testing image/scanned OCR locally).
2. **Database:** Create the MySQL database and apply `database\schema.sql` (or `backend\schema_only.sql`).
3. **Backend Configuration:** Copy `backend\src\main\resources\application-local.properties.example` to `backend\src\main\resources\application-local.properties` (do not commit local secrets) and set your local MySQL credentials and optional Gemini API key via environment variables or local properties.
4. **Frontend Configuration:** Copy `frontend\.env.example` to `frontend\.env` if overriding `VITE_API_BASE_URL` (defaults to `http://localhost:8080` in local development).
5. **Run Backend & Frontend:**
   - Backend (from `backend\`): `mvn spring-boot:run`
   - Frontend (from `frontend\`): `npm install` then `npm run dev`

## Testing & Verification

- **Backend integration tests (from `backend\`):** `mvn test`
- **Frontend production build (from `frontend\`):** `npm run build`
- **Detailed test & verification history:** See `docs\verification-log.md`.

## AI Tool Disclosure

- AI assistance was used during development to help draft code, structure tests, and organize documentation; all code, tests, configurations, and verification results were reviewed and run locally.
