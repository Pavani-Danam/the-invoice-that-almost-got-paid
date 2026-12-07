# the-invoice-that-almost-got-paid

Full-stack invoice extraction, validation, and human-review workflow built with a Java 21 / Spring Boot 3.3.5 backend (invoice-verification-backend) and a React + Vite frontend.

## Stack & Architecture

- Backend: Spring Boot 3.3.5 on Java 21, Spring Data JPA with MySQL, PDFBox / OCR text extraction, structured invoice parsing, validation (NEEDS_HUMAN_REVIEW, CLEARED_FOR_HANDOFF, HELD_FOR_REVIEW), SHA-256 duplicate detection, and batch/invoice APIs (/api/batches, /api/batches/{batchId}/files, /api/batches/{batchId}, /api/invoices).
- Frontend: React + Vite (UPLOAD_CHUNK_SIZE = 25, MAX_BATCH_FILES = 300), chunked batch uploads and polling, invoice audit detail view, inline edits, human review decisions, retry handling, and loading/error states.
- Docs: architecture.md, design-system.md, product-scope.md, and verification-log.md.

## Local Verification

- Backend tests: cd backend; mvn test
- Frontend build: cd frontend; npm run build

