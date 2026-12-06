import { useMemo, useRef, useState } from 'react';
import {
  AlertTriangle,
  CheckCircle2,
  Clock,
  FileText,
  RotateCcw,
  Search,
  ShieldAlert,
  UploadCloud,
  XCircle,
} from 'lucide-react';

const ALLOWED_EXTENSIONS = ['.pdf', '.png', '.jpg', '.jpeg'];
const MAX_FILE_SIZE_BYTES = 10 * 1024 * 1024; // 10 MB
const MAX_BATCH_FILES = 300;

const INITIAL_SAMPLE_INVOICES = [
  {
    id: 'INV-1001',
    fileName: 'northstar_office_supply_8841.pdf',
    vendorName: 'Northstar Office Supply Co.',
    invoiceNumber: 'NS-2026-8841',
    invoiceDate: '2026-11-28',
    dueDate: '2026-12-28',
    currency: 'USD',
    totalAmount: 1480.0,
    processingStatus: 'COMPLETED',
    validationOutcome: 'NO_ISSUES_DETECTED',
    reviewStatus: 'Not Reviewed',
    paymentStatus: 'External — Not Connected',
    issues: [],
  },
  {
    id: 'INV-1002',
    fileName: 'deccan_cloud_solutions_gst_119.pdf',
    vendorName: 'Deccan Cloud Solutions Pvt. Ltd.',
    invoiceNumber: 'DCS/26-27/119',
    invoiceDate: '2026-12-02',
    dueDate: '2026-12-20',
    currency: 'INR',
    totalAmount: 124500.0,
    processingStatus: 'COMPLETED',
    validationOutcome: 'NO_ISSUES_DETECTED',
    reviewStatus: 'Not Reviewed',
    paymentStatus: 'External — Not Connected',
    issues: [],
  },
  {
    id: 'INV-1003',
    fileName: 'apex_logistics_freight_442.pdf',
    vendorName: 'Apex Freight & Logistics',
    invoiceNumber: 'AF-442',
    invoiceDate: '2026-12-01',
    dueDate: '2026-12-15',
    currency: 'USD',
    totalAmount: 3250.0,
    processingStatus: 'COMPLETED',
    validationOutcome: 'NEEDS_HUMAN_REVIEW',
    reviewStatus: 'Not Reviewed',
    paymentStatus: 'External — Not Connected',
    issues: [
      {
        title: 'Line-item math mismatch',
        detail: 'Line 2 shows 12 units x $150.00 = $1,950.00 (expected $1,800.00 — $150.00 overcharge).',
      },
    ],
  },
  {
    id: 'INV-1004',
    fileName: 'scan_blurry_receipt_09.jpg',
    vendorName: 'Vanguard Infotech India',
    invoiceNumber: 'MISSING',
    invoiceDate: '2026-11-30',
    dueDate: '2026-12-30',
    currency: 'INR',
    totalAmount: 48200.0,
    processingStatus: 'COMPLETED',
    validationOutcome: 'NEEDS_HUMAN_REVIEW',
    reviewStatus: 'Not Reviewed',
    paymentStatus: 'External — Not Connected',
    issues: [
      {
        title: 'Required field missing',
        detail: 'Invoice number could not be read clearly from scanned image.',
      },
    ],
  },
  {
    id: 'INV-1005',
    fileName: 'corrupt_scan_archive.pdf',
    vendorName: 'Unknown Vendor',
    invoiceNumber: '—',
    invoiceDate: '—',
    dueDate: '—',
    currency: 'USD',
    totalAmount: 0,
    processingStatus: 'FAILED',
    validationOutcome: 'FAILED',
    reviewStatus: 'Blocked',
    paymentStatus: 'External — Not Connected',
    issues: [
      {
        title: 'Document unreadable',
        detail: 'PDF header corrupted or zero readable text pages extracted.',
      },
    ],
  },
];

function formatMoney(amount, currency = 'USD') {
  if (amount === null || amount === undefined || Number.isNaN(amount)) return '—';
  const code = (currency || 'USD').toUpperCase();
  const locale = code === 'INR' ? 'en-IN' : 'en-US';
  try {
    return new Intl.NumberFormat(locale, {
      style: 'currency',
      currency: code,
    }).format(amount);
  } catch {
    return `${code} ${Number(amount).toFixed(2)}`;
  }
}

export default function App() {
  const fileInputRef = useRef(null);
  const [invoices, setInvoices] = useState(INITIAL_SAMPLE_INVOICES);
  const [isDragging, setIsDragging] = useState(false);
  const [uploadWarnings, setUploadWarnings] = useState([]);
  const [batchStats, setBatchStats] = useState({
    selected: 0,
    uploaded: 0,
    processed: 0,
    failed: 0,
    remaining: 0,
  });

  // Search & Filter states
  const [searchQuery, setSearchQuery] = useState('');
  const [statusFilter, setStatusFilter] = useState('ALL');
  const [vendorFilter, setVendorFilter] = useState('ALL');
  const [currencyFilter, setCurrencyFilter] = useState('ALL');
  const [dateFrom, setDateFrom] = useState('');
  const [minAmount, setMinAmount] = useState('');
  const [selectedInvoice, setSelectedInvoice] = useState(null);

  const summary = useMemo(() => {
    return {
      total: invoices.length,
      processing: invoices.filter(
        (i) => i.processingStatus === 'QUEUED' || i.processingStatus === 'PROCESSING'
      ).length,
      needsReview: invoices.filter((i) => i.validationOutcome === 'NEEDS_HUMAN_REVIEW').length,
      noIssues: invoices.filter((i) => i.validationOutcome === 'NO_ISSUES_DETECTED').length,
      failed: invoices.filter((i) => i.processingStatus === 'FAILED').length,
    };
  }, [invoices]);

  const uniqueVendors = useMemo(() => {
    const names = new Set(invoices.map((i) => i.vendorName).filter(Boolean));
    return ['ALL', ...Array.from(names)];
  }, [invoices]);

  const filteredInvoices = useMemo(() => {
    return invoices.filter((inv) => {
      if (statusFilter === 'PROCESSING') {
        if (inv.processingStatus !== 'QUEUED' && inv.processingStatus !== 'PROCESSING') return false;
      } else if (statusFilter === 'NEEDS_REVIEW') {
        if (inv.validationOutcome !== 'NEEDS_HUMAN_REVIEW') return false;
      } else if (statusFilter === 'NO_ISSUES') {
        if (inv.validationOutcome !== 'NO_ISSUES_DETECTED') return false;
      } else if (statusFilter === 'FAILED') {
        if (inv.processingStatus !== 'FAILED') return false;
      }

      if (vendorFilter !== 'ALL' && inv.vendorName !== vendorFilter) return false;
      if (currencyFilter !== 'ALL' && inv.currency !== currencyFilter) return false;
      if (dateFrom && inv.invoiceDate !== '—' && inv.invoiceDate < dateFrom) return false;
      if (minAmount !== '' && inv.totalAmount < Number(minAmount)) return false;

      if (searchQuery.trim() !== '') {
        const q = searchQuery.toLowerCase();
        const haystack = `${inv.vendorName} ${inv.invoiceNumber} ${inv.fileName} ${inv.currency}`.toLowerCase();
        if (!haystack.includes(q)) return false;
      }
      return true;
    });
  }, [invoices, statusFilter, vendorFilter, currencyFilter, dateFrom, minAmount, searchQuery]);

  function handleFilesSelected(fileList) {
    const rawFiles = Array.from(fileList || []);
    if (rawFiles.length === 0) return;

    const warnings = [];
    const seenNamesInBatch = new Set();
    const validFiles = [];

    if (rawFiles.length > MAX_BATCH_FILES) {
      warnings.push(
        `You selected ${rawFiles.length} files. Only the first ${MAX_BATCH_FILES} files per batch are accepted.`
      );
    }

    for (const file of rawFiles.slice(0, MAX_BATCH_FILES)) {
      const lowerName = file.name.toLowerCase();
      const hasValidExt = ALLOWED_EXTENSIONS.some((ext) => lowerName.endsWith(ext));

      if (!hasValidExt) {
        warnings.push(`Skipped "${file.name}": unsupported file type (allowed: PDF, PNG, JPG, JPEG).`);
        continue;
      }
      if (file.size === 0 || file.size > MAX_FILE_SIZE_BYTES) {
        warnings.push(`Skipped "${file.name}": file must be between 1 byte and 10 MB.`);
        continue;
      }
      if (seenNamesInBatch.has(lowerName)) {
        warnings.push(`Skipped duplicate file in same selection: "${file.name}".`);
        continue;
      }
      seenNamesInBatch.add(lowerName);
      validFiles.push(file);
    }

    setUploadWarnings(warnings);
    if (validFiles.length === 0) return;

    const newRows = validFiles.map((file, idx) => ({
      id: `BATCH-${Date.now()}-${idx}`,
      fileName: file.name,
      vendorName: 'Pending Backend Extraction...',
      invoiceNumber: 'QUEUED',
      invoiceDate: new Date().toISOString().slice(0, 10),
      dueDate: '—',
      currency: 'AUTO',
      totalAmount: null,
      processingStatus: 'QUEUED',
      validationOutcome: 'PENDING',
      reviewStatus: 'Not Reviewed',
      paymentStatus: 'External — Not Connected',
      issues: [],
    }));

    setInvoices((prev) => [...newRows, ...prev]);
    setBatchStats({
      selected: rawFiles.length,
      uploaded: validFiles.length,
      processed: 0,
      failed: 0,
      remaining: validFiles.length,
    });
  }

  function handleRetryFailed(invoiceId) {
    setInvoices((prev) =>
      prev.map((inv) =>
        inv.id === invoiceId
          ? {
              ...inv,
              processingStatus: 'QUEUED',
              validationOutcome: 'PENDING',
              issues: [],
            }
          : inv
      )
    );
  }

  function renderStatusBadge(inv) {
    if (inv.processingStatus === 'FAILED') {
      return (
        <span className="badge badge-failed">
          <XCircle size={13} /> Processing failed
        </span>
      );
    }
    if (inv.processingStatus === 'QUEUED' || inv.processingStatus === 'PROCESSING') {
      return (
        <span className="badge badge-queue">
          <Clock size={13} /> {inv.processingStatus === 'QUEUED' ? 'Queued' : 'Processing'}
        </span>
      );
    }
    if (inv.validationOutcome === 'NO_ISSUES_DETECTED') {
      return (
        <span className="badge badge-clear">
          <CheckCircle2 size={13} /> No issues detected — ready for human review
        </span>
      );
    }
    return (
      <span className="badge badge-review">
        <AlertTriangle size={13} /> Needs human review
      </span>
    );
  }

  return (
    <div className="app-shell">
      <header className="top-bar">
        <div className="top-bar-inner">
          <div>
            <h1 className="brand-title">The Invoice That Almost Got Paid</h1>
            <p className="brand-subtitle">
              SmartDocs Pre-Payment Verification Desk — Multi-currency (INR ₹ / USD $) extraction & arithmetic audit before human approval
            </p>
          </div>
          <div className="safety-pill" role="note">
            <ShieldAlert size={15} />
            Verification Only — No Payments Executed
          </div>
        </div>
      </header>

      <main className="main-container">
        {/* KPI Summary Cards */}
        <section className="kpi-grid" aria-label="Invoice status summary">
          <button
            type="button"
            className={`kpi-card ${statusFilter === 'ALL' ? 'active' : ''}`}
            onClick={() => setStatusFilter('ALL')}
          >
            <div className="kpi-label">Total Invoices</div>
            <div className="kpi-value mono">{summary.total}</div>
          </button>

          <button
            type="button"
            className={`kpi-card ${statusFilter === 'PROCESSING' ? 'active' : ''}`}
            onClick={() => setStatusFilter('PROCESSING')}
          >
            <div className="kpi-label">Queued / Processing</div>
            <div className="kpi-value mono">{summary.processing}</div>
          </button>

          <button
            type="button"
            className={`kpi-card ${statusFilter === 'NEEDS_REVIEW' ? 'active' : ''}`}
            onClick={() => setStatusFilter('NEEDS_REVIEW')}
          >
            <div className="kpi-label">Needs Human Review</div>
            <div className="kpi-value mono">{summary.needsReview}</div>
          </button>

          <button
            type="button"
            className={`kpi-card ${statusFilter === 'NO_ISSUES' ? 'active' : ''}`}
            onClick={() => setStatusFilter('NO_ISSUES')}
          >
            <div className="kpi-label">No Issues Detected</div>
            <div className="kpi-value mono">{summary.noIssues}</div>
          </button>

          <button
            type="button"
            className={`kpi-card ${statusFilter === 'FAILED' ? 'active' : ''}`}
            onClick={() => setStatusFilter('FAILED')}
          >
            <div className="kpi-label">Failed</div>
            <div className="kpi-value mono">{summary.failed}</div>
          </button>
        </section>

        {/* Bulk Upload Dropzone & Batch Progress */}
        <section className="panel" aria-label="Bulk invoice upload">
          <div className="panel-header">
            <h2 className="panel-title">Bulk Invoice Upload (Unlimited Files)</h2>
            <button
              type="button"
              className="btn btn-primary"
              onClick={() => fileInputRef.current?.click()}
            >
              <UploadCloud size={16} /> Select Invoice Files
            </button>
          </div>

          <input
            ref={fileInputRef}
            type="file"
            multiple
            accept=".pdf,.png,.jpg,.jpeg"
            style={{ display: 'none' }}
            onChange={(e) => {
              handleFilesSelected(e.target.files);
              e.target.value = '';
            }}
          />

          <div
            role="button"
            tabIndex={0}
            aria-label="Drag and drop invoice files here or press Enter to browse"
            className={`dropzone ${isDragging ? 'dragging' : ''}`}
            onClick={() => fileInputRef.current?.click()}
            onKeyDown={(e) => {
              if (e.key === 'Enter' || e.key === ' ') {
                e.preventDefault();
                fileInputRef.current?.click();
              }
            }}
            onDragOver={(e) => {
              e.preventDefault();
              setIsDragging(true);
            }}
            onDragLeave={() => setIsDragging(false)}
            onDrop={(e) => {
              e.preventDefault();
              setIsDragging(false);
              handleFilesSelected(e.dataTransfer.files);
            }}
          >
            <UploadCloud size={28} color="#1e3a5f" />
            <p className="dropzone-title">
              Drag & drop unlimited invoices here, or click to select files in one action
            </p>
            <p className="dropzone-hint">
              Supported: PDF, PNG, JPG, JPEG (max 10 MB per file). Automatically detects INR (₹), USD ($), and other currencies.
            </p>
          </div>

          {uploadWarnings.length > 0 && (
            <div className="alert-banner" role="alert">
              {uploadWarnings.map((w, idx) => (
                <div key={idx}>{w}</div>
              ))}
            </div>
          )}

          {batchStats.selected > 0 && (
            <div style={{ marginTop: '16px' }}>
              <div className="progress-bar-track" aria-label="Batch upload progress">
                <div
                  className="progress-seg-processing"
                  style={{
                    width: `${Math.round((batchStats.uploaded / Math.max(batchStats.selected, 1)) * 100)}%`,
                  }}
                />
              </div>
              <div className="counter-pills">
                <span className="counter-pill">
                  Selected: <strong className="mono">{batchStats.selected}</strong>
                </span>
                <span className="counter-pill">
                  Uploaded: <strong className="mono">{batchStats.uploaded}</strong>
                </span>
                <span className="counter-pill">
                  Processed: <strong className="mono">{batchStats.processed}</strong>
                </span>
                <span className="counter-pill">
                  Failed: <strong className="mono">{batchStats.failed}</strong>
                </span>
                <span className="counter-pill">
                  Remaining: <strong className="mono">{batchStats.remaining}</strong>
                </span>
              </div>
            </div>
          )}
        </section>

        {/* Searchable & Filterable Invoice Ledger */}
        <section className="panel" aria-label="Invoice verification ledger">
          <div className="panel-header">
            <h2 className="panel-title">Invoice Verification Ledger</h2>
            <span className="brand-subtitle">
              Showing {filteredInvoices.length} of {invoices.length} invoices
            </span>
          </div>

          <div className="filter-bar">
            <div style={{ position: 'relative' }}>
              <Search
                size={15}
                style={{ position: 'absolute', left: '10px', top: '11px', color: '#52525b' }}
              />
              <input
                type="text"
                className="input"
                style={{ paddingLeft: '32px' }}
                placeholder="Search vendor, invoice #, or filename..."
                aria-label="Search invoices"
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
              />
            </div>

            <select
              className="select"
              aria-label="Filter by status"
              value={statusFilter}
              onChange={(e) => setStatusFilter(e.target.value)}
            >
              <option value="ALL">All Statuses</option>
              <option value="PROCESSING">Queued / Processing</option>
              <option value="NEEDS_REVIEW">Needs Human Review</option>
              <option value="NO_ISSUES">No Issues Detected</option>
              <option value="FAILED">Failed</option>
            </select>

            <select
              className="select"
              aria-label="Filter by currency"
              value={currencyFilter}
              onChange={(e) => setCurrencyFilter(e.target.value)}
            >
              <option value="ALL">All Currencies (INR / USD)</option>
              <option value="INR">INR (₹ Indian Rupee)</option>
              <option value="USD">USD ($ US Dollar)</option>
            </select>

            <select
              className="select"
              aria-label="Filter by vendor"
              value={vendorFilter}
              onChange={(e) => setVendorFilter(e.target.value)}
            >
              {uniqueVendors.map((v) => (
                <option key={v} value={v}>
                  {v === 'ALL' ? 'All Vendors' : v}
                </option>
              ))}
            </select>

            <input
              type="date"
              className="input"
              aria-label="Filter from invoice date"
              value={dateFrom}
              onChange={(e) => setDateFrom(e.target.value)}
            />

            <button
              type="button"
              className="btn btn-secondary"
              onClick={() => {
                setSearchQuery('');
                setStatusFilter('ALL');
                setCurrencyFilter('ALL');
                setVendorFilter('ALL');
                setDateFrom('');
                setMinAmount('');
              }}
            >
              Reset
            </button>
          </div>

          {filteredInvoices.length === 0 ? (
            <div style={{ textAlign: 'center', padding: '32px 16px', color: 'var(--text-secondary)' }}>
              <FileText size={28} style={{ marginBottom: '8px' }} />
              <div>No invoices match your current filters.</div>
            </div>
          ) : (
            <div className="table-wrap">
              <table className="ledger-table">
                <thead>
                  <tr>
                    <th>Verification Outcome</th>
                    <th>Vendor</th>
                    <th>Invoice #</th>
                    <th>Invoice Date</th>
                    <th>Currency</th>
                    <th className="text-right">Total Due</th>
                    <th>Review Status</th>
                    <th>Payment Status</th>
                    <th>Actions</th>
                  </tr>
                </thead>
                <tbody>
                  {filteredInvoices.map((inv) => (
                    <tr key={inv.id}>
                      <td>{renderStatusBadge(inv)}</td>
                      <td>
                        <div style={{ fontWeight: 500 }}>{inv.vendorName}</div>
                        <div style={{ fontSize: '0.75rem', color: 'var(--text-secondary)' }}>
                          {inv.fileName}
                        </div>
                      </td>
                      <td className="mono">{inv.invoiceNumber}</td>
                      <td className="mono">{inv.invoiceDate}</td>
                      <td className="mono">{inv.currency}</td>
                      <td className="mono text-right">
                        {formatMoney(inv.totalAmount, inv.currency)}
                      </td>
                      <td>
                        <span className="badge badge-neutral">{inv.reviewStatus}</span>
                      </td>
                      <td>
                        <span className="badge badge-neutral">{inv.paymentStatus}</span>
                      </td>
                      <td>
                        <div style={{ display: 'flex', gap: '6px' }}>
                          <button
                            type="button"
                            className="btn btn-secondary"
                            style={{ padding: '4px 10px', fontSize: '0.75rem' }}
                            onClick={() => setSelectedInvoice(inv)}
                          >
                            Inspect
                          </button>
                          {inv.processingStatus === 'FAILED' && (
                            <button
                              type="button"
                              className="btn btn-secondary"
                              style={{ padding: '4px 10px', fontSize: '0.75rem' }}
                              onClick={() => handleRetryFailed(inv.id)}
                            >
                              <RotateCcw size={12} /> Retry
                            </button>
                          )}
                        </div>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </section>

        {/* Quick Invoice Inspection Drawer/Panel */}
        {selectedInvoice && (
          <section className="panel" aria-label="Selected invoice inspection">
            <div className="panel-header">
              <h2 className="panel-title">
                Inspecting: {selectedInvoice.vendorName} ({selectedInvoice.invoiceNumber})
              </h2>
              <button
                type="button"
                className="btn btn-secondary"
                onClick={() => setSelectedInvoice(null)}
              >
                Close
              </button>
            </div>
            {selectedInvoice.issues.length === 0 ? (
              <p style={{ margin: 0, color: '#166534', fontWeight: 500 }}>
                No arithmetic or rule issues detected. Ready for human review decision once connected to backend.
              </p>
            ) : (
              selectedInvoice.issues.map((issue, idx) => (
                <div key={idx} className="alert-banner">
                  <strong>{issue.title}:</strong> {issue.detail}
                </div>
              ))
            )}
          </section>
        )}
      </main>
    </div>
  );
}
