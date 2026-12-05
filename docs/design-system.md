# Design System — The Invoice That Almost Got Paid

## 1. Visual Concept: "Editorial Audit Desk"
- **Design Metaphor:** Inspired by high-clarity financial audit ledgers and precision editorial print—warm archival paper surfaces paired with crisp ink typography, tabular numbers, and high-contrast semantic stamps.
- **Why This Stands Out:** Instead of a generic dark-blue SaaS admin template or cluttered boxes, the interface treats every invoice like an evidence dossier on an auditor's desk: calm neutral backgrounds keep eye strain low during 300-file batch reviews, while amber/crimson stamps draw attention strictly to mathematical discrepancies and missing fields.

---

## 2. Color Palette (Accessible High-Contrast Tokens)
| Token Name | Hex Value | Usage |
|---|---|---|
| `--bg-canvas` | `#F7F6F2` | Warm archival off-white page background |
| `--bg-surface` | `#FFFFFF` | Elevated cards, invoice ledger rows, and detail panels |
| `--bg-subtle` | `#EFECE6` | Table headers, secondary panels, and dropzone resting fill |
| `--text-primary` | `#18181B` | Primary ink for headings, vendor names, and amounts (15.8:1 contrast) |
| `--text-secondary` | `#52525B` | Field labels, timestamps, and helper copy |
| `--border-hairline` | `#E2DFD7` | Crisp 1px structural dividers |
| `--accent-primary` | `#1E3A5F` | Deep Prussian Navy for primary actions, active filters, and focus rings |
| `--status-review-bg` / `-fg` | `#FEF3C7` / `#92400E` | **Needs Human Review** badge & warning highlight (Amber) |
| `--status-clear-bg` / `-fg` | `#DCFCE7` / `#166534` | **No Issues Detected — Ready for Human Review** badge (Forest Green) |
| `--status-failed-bg` / `-fg` | `#FEE2E2` / `#991B1B` | **Processing Failed** & critical math error alert (Crimson) |
| `--status-queue-bg` / `-fg` | `#E0F2FE` / `#075985` | **Queued / Processing** active state (Slate Blue) |

---

## 3. Typography & Numeric Precision
- **Primary UI Font:** `'Inter', system-ui, -apple-system, sans-serif` — clean, highly legible at small table sizes.
- **Monospace / Financial Numbers Font:** `'JetBrains Mono', 'Consolas', monospace` with `font-variant-numeric: tabular-nums` — every invoice number, quantity, unit price, tax amount, and total aligns vertically down columns so discrepancies stand out at a glance.
- **Type Scale:**
  - Page Title: `24px` (`1.5rem`), Semi-Bold (`600`), tight tracking (`-0.02em`)
  - Section Heading: `16px` (`1rem`), Semi-Bold (`600`)
  - Body / Table Cell: `14px` (`0.875rem`), Regular (`400`), line-height `1.5`
  - Badge / Micro-label: `12px` (`0.75rem`), Medium (`500`), uppercase tracking (`0.04em`)

---

## 4. Spacing, Layout & Component Style
- **Spacing Scale:** Strict `4px` base grid (`8px`, `12px`, `16px`, `24px`, `32px`).
- **Max Container Width:** `1360px` centered with `24px` horizontal gutters on desktop and `16px` on mobile.
- **Cards & Surfaces:** `8px` border radius, `1px solid var(--border-hairline)`, subtle elevation (`0 1px 2px rgba(24, 24, 27, 0.04)`). No heavy drop shadows or decorative gradients.
- **Buttons:** Clear text labels paired with icons (`Upload Invoices`, `Retry Failed`, `Save & Re-Validate`, `Record Decision`). Zero decorative or non-functional buttons.

---

## 5. Key Screen Designs & States

### A. Top Command Bar & KPI Summary Strip
- **Header:** App title *"The Invoice That Almost Got Paid"* with a persistent subtitle banner: *"Pre-Payment Verification Desk — No payments are executed by this system."*
- **5 Metric Cards:** `Total Invoices`, `Processing`, `Needs Human Review`, `No Issues Detected`, `Failed`. Clicking any card filters the ledger table immediately.

### B. Bulk Upload Dropzone & Live Batch Progress Monitor
- **Dropzone:** Large dashed target accepting drag-and-drop or multi-file picker (`multiple` attribute enabled for 200–300 files). Displays allowed formats (`.pdf`, `.png`, `.jpg`, `.jpeg`), max size (`10 MB/file`), and an honest note: *"Large batches of 200–300 invoices process in steady waves of 4 files at a time so your browser stays responsive."*
- **Batch Progress Strip (visible during and after upload):**
  - Segmented progress bar showing `Completed`, `Needs Review`, `Failed`, and `Remaining`.
  - Live counter pills: `Selected`, `Uploaded`, `Processed`, `Failed`, `Remaining`.
  - Expandable per-file status drawer with individual retry buttons for failed files.

### C. Searchable & Filterable Invoice Ledger Table
- **Filter Controls:** Search input (vendor name, invoice #, PO #), Status dropdown (`All`, `Queued/Processing`, `No Issues Detected`, `Needs Human Review`, `Failed`), Review Decision dropdown, Date range inputs, and Min/Max Amount inputs.
- **Columns:** Status Stamp, Vendor Name, Invoice #, Invoice Date, Total Amount (right-aligned tabular monospace), Issues Count, Review Decision, and Payment Status pill (`External — Not Connected`).
- **Mobile Layout:** Collapses cleanly into stacked audit cards below `768px` width with horizontal scroll protection.

### D. Invoice Detail & Human Review Workbench
- **Split-Pane Layout (Desktop) / Stacked Layout (Mobile):**
  - **Left Column — Validation Findings & Decision Box:**
    - Prominent outcome banner (`Needs Human Review` or `No Issues Detected — Ready for Human Review`).
    - Issue cards explaining **What was found** and **Why it matters** for every discrepancy.
    - **Human Review Decision Panel:** Reviewer name input, decision selector (`Cleared for Payment Handoff`, `Hold / Needs Vendor Clarification`, `Reject Invoice`), notes box, and `Record Human Decision` button.
  - **Right Column — Editable Extracted Fields & Line Items:**
    - Editable inputs for header fields and line-item rows (`Description`, `Qty`, `Unit Price`, `Line Amount`), highlighting `MISSING` or `UNCERTAIN` fields with an amber border.
    - `Save Corrections & Re-Check Math` button that persists edits and updates validation findings immediately.

### E. Explicit UI States (No Blank Screens)
- **Loading State:** Skeleton rows in the invoice table and spinner indicators on active file rows.
- **Empty State:** Friendly illustration/icon with *"No invoices uploaded yet — drop a single invoice or a batch of up to 300 files above to start verification."*
- **Success State:** Non-intrusive toast confirmation when edits are re-validated or a human review decision is recorded.
- **Error State:** Clear inline alert banner explaining upload rejections (e.g., unsupported file type or >10 MB file) or backend connection errors with a retry action.
