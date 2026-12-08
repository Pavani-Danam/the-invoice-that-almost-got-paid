# The Invoice That Almost Got Paid
## Project Submission — Pavani Danam

### 1. The problem, in my words

A city council’s accounts team handles hundreds of supplier invoices every week, often as PDFs or scanned documents. Manually retyping invoice details into a payment system can lead to data-entry errors and duplicate payments—for example, an invoice being paid twice.

The council needs a tool that extracts key invoice information, identifies duplicate or questionable entries, and clearly separates invoices that appear complete from those that require human review.

### 2. Questions I asked—and what I would still ask

**Questions I would ask the council’s accounts team**

- Which fields are mandatory before an invoice can be approved—for example, vendor name, invoice number, invoice date, currency, total due, or purchase order (PO) number?
- Should duplicate detection block identical files, flag matching vendor and invoice numbers, or do both? How should credit notes and revised invoices be handled?
- What rounding tolerance is acceptable when checking line items, subtotals, tax, and the total due?
- How should blank pages, skewed scans, and unrelated files be labeled and stored?
- Which review statuses and payment states, such as *Paid* and *Not Paid*, do clerks use before payment handoff?

**Questions I would still ask**

- Which currencies and date formats, such as DD/MM/YYYY or MM/DD/YYYY, are most common among council suppliers?
- What format or system does the payment team use after a clerk clears an invoice?

### 3. Assumptions I made

- I treated vendor name, invoice number, invoice date, currency, and total due as the core required fields. Invoices with these fields present and readable are marked `NO_ISSUES_DETECTED`; missing or uncertain information is routed to `NEEDS_HUMAN_REVIEW`.
- Blank pages and unrelated non-invoice documents are marked `INVALID_DOCUMENT`. They remain persisted in the database rather than being silently discarded.
- Duplicate uploads are blocked with a warning popup. The application also checks file hashes and matching vendor-plus-invoice-number details to help reduce duplicate-payment risk.
- The ledger formats INR and USD amounts using `₹` and `$`. Missing or unreadable values are shown as a dash (`—`) rather than being guessed.

### 4. What I built

I built **The Invoice That Almost Got Paid**, a web application with a React (Vite) frontend and a Spring Boot backend connected to MySQL.

The application supports batch and chunked file uploads, PDF text extraction, and Tesseract OCR for scanned documents. It then extracts structured invoice fields and applies deterministic validation rules.

The verification ledger allows clerks to filter and inspect invoices, edit extracted fields, record review decisions, and track payment status as *Paid* or *Not Paid*.

Key backend services include:

- `DocumentTextExtractionService` — extracts text from PDFs and uses Tesseract OCR for scanned documents.
- `StructuredInvoiceExtractionService` — identifies and structures invoice fields.
- `InvoiceValidationService` — applies validation rules and assigns invoice statuses.

### 5. How to run the application

Run the following commands from the project directory in PowerShell.

**Build check**

```powershell
cd "C:\Users\DANAM VIJAYALAXMI\Desktop\the-invoice-that-almost-got-paid"
mvn -f ".\backend\pom.xml" test-compile
npm --prefix ".\frontend" run build
```

**Start the backend**

```powershell
cd "C:\Users\DANAM VIJAYALAXMI\Desktop\the-invoice-that-almost-got-paid"
mvn -f ".\backend\pom.xml" spring-boot:run
```

**Start the frontend**  
Open a separate PowerShell terminal:

```powershell
cd "C:\Users\DANAM VIJAYALAXMI\Desktop\the-invoice-that-almost-got-paid\frontend"
npm run dev
```

### 6. How I checked it works

I tested invoice uploads, field extraction, status display, duplicate warnings, and database persistence using sample PDFs and images. The checks included missing-field and human-review cases, duplicate uploads, and blank or non-invoice files.

I also verified the backend compilation and frontend production build, then pushed the code to the project repository.

- **Repository:** https://github.com/Pavani-Danam/the-invoice-that-almost-got-paid
- **Commit:** `1535c44`

### 7. How I used AI tools

I used AI tools to help inspect and refine the backend extraction and validation logic, review the React ledger and upload behavior, draft documentation, and troubleshoot build and Git commands.

I reviewed the code changes, ran the build checks, and pushed the final repository myself.

### 8. What I would do next

With more time, I would:

- Add automated unit and integration tests for difficult OCR outputs, arithmetic discrepancies, and duplicate scenarios.
- Improve image preprocessing to handle skewed, rotated, or low-contrast scans more reliably.
- Add export support for invoices that have been cleared for payment handoff.

### 9. Demo

**Demo video (3–5 minutes):** https://drive.google.com/file/d/1RjKiJ3CruHF0HQuB0Res2ajMZF3pH1ex/view?usp=drivesdk


