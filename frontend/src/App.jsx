import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  AlertTriangle,
  CheckCircle2,
  FileSpreadsheet,
  FileText,
  FolderUp,
  Loader2,
  RefreshCw,
  RotateCcw,
  Search,
  ShieldAlert,
  X,
} from "lucide-react";

const API_BASE = (import.meta.env.VITE_API_BASE_URL || "http://localhost:8080").replace(/\/+$/, "");
const MAX_FILE_BYTES = 10 * 1024 * 1024;
const MAX_BATCH_FILES = 300;
const UPLOAD_CHUNK_SIZE = 25;
const ALLOWED_EXTENSIONS = new Set(["pdf", "png", "jpg", "jpeg"]);

const SAMPLE_DEMO_INVOICES = [
  {
    invoiceId: "demo-101",
    batchId: "DEMO",
    batchName: "Sample Preview Only",
    originalFilename: "sample_northstar_8841.pdf",
    processingStatus: "COMPLETED",
    extractionSource: "RULE_FALLBACK",
    validationOutcome: "NO_ISSUES_DETECTED",
    validationOutcomeLabel: "No issues detected — ready for human review",
    reviewStatus: "NOT_REVIEWED",
    paymentStatus: "EXTERNAL_NOT_CONNECTED",
    vendorName: "Northstar Office Supply Co.",
    invoiceNumber: "NS-2026-8841",
    invoiceDate: "2026-11-28",
    currency: "USD",
    totalAmount: 1480.0,
    validationIssueCount: 0,
    isSamplePreview: true,
  },
  {
    invoiceId: "demo-102",
    batchId: "DEMO",
    batchName: "Sample Preview Only",
    originalFilename: "sample_apex_freight_442.pdf",
    processingStatus: "COMPLETED",
    extractionSource: "RULE_FALLBACK",
    validationOutcome: "NEEDS_HUMAN_REVIEW",
    validationOutcomeLabel: "Needs human review",
    reviewStatus: "NOT_REVIEWED",
    paymentStatus: "EXTERNAL_NOT_CONNECTED",
    vendorName: "Apex Freight & Logistics",
    invoiceNumber: "AF-442",
    invoiceDate: "2026-12-01",
    currency: "USD",
    totalAmount: 3250.0,
    validationIssueCount: 1,
    isSamplePreview: true,
  },
];

function getExtension(filename = "") {
  const idx = filename.lastIndexOf(".");
  if (idx < 0 || idx === filename.length - 1) return "";
  return filename.slice(idx + 1).toLowerCase();
}

function formatMoney(amount, currency) {
  if (amount === null || amount === undefined || Number.isNaN(Number(amount))) {
    return "—";
  }
  const num = Number(amount);
  const formatted = num.toLocaleString(undefined, {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  });
  if (currency === "INR") return `₹${formatted}`;
  if (currency === "USD") return `$${formatted}`;
  return currency ? `${currency} ${formatted}` : formatted;
}

function formatOutcomeBadge(outcome, processingStatus) {
  if (processingStatus === "FAILED" || outcome === "FAILED") {
    return {
      label: "Processing failed",
      bg: "var(--status-failed-bg)",
      fg: "var(--status-failed-fg)",
    };
  }
  if (outcome === "NO_ISSUES_DETECTED") {
    return {
      label: "No issues detected — ready for human review",
      bg: "var(--status-clear-bg)",
      fg: "var(--status-clear-fg)",
    };
  }
  if (outcome === "NEEDS_HUMAN_REVIEW") {
    return {
      label: "Needs human review",
      bg: "var(--status-review-bg)",
      fg: "var(--status-review-fg)",
    };
  }
  if (["QUEUED", "PROCESSING", "TEXT_EXTRACTED", "FIELDS_EXTRACTED"].includes(processingStatus)) {
    return {
      label: `Processing (${processingStatus})`,
      bg: "var(--status-queue-bg)",
      fg: "var(--status-queue-fg)",
    };
  }
  return {
    label: "Pending validation",
    bg: "var(--status-queue-bg)",
    fg: "var(--status-queue-fg)",
  };
}

function formatReviewStatus(status) {
  if (!status || status === "NOT_REVIEWED") return "Not Reviewed";
  if (status === "CLEARED_FOR_HANDOFF") return "Cleared for Handoff";
  if (status === "HELD_FOR_REVIEW") return "Held for Review";
  return status.replace(/_/g, " ");
}

export default function App() {
  const fileInputRef = useRef(null);
  const activePollTimerRef = useRef(null);

  const [invoices, setInvoices] = useState([]);
  const [loadingInvoices, setLoadingInvoices] = useState(true);
  const [backendError, setBackendError] = useState("");
  const [showSamplePreview, setShowSamplePreview] = useState(false);

  const [searchQuery, setSearchQuery] = useState("");
  const [statusFilter, setStatusFilter] = useState("ALL");
  const [currencyFilter, setCurrencyFilter] = useState("ALL");
  const [vendorFilter, setVendorFilter] = useState("ALL");
  const [dateFilter, setDateFilter] = useState("");

  const [isDragging, setIsDragging] = useState(false);
  const [isUploading, setIsUploading] = useState(false);
  const [uploadNotice, setUploadNotice] = useState("");
  const [uploadError, setUploadError] = useState("");
  const [activeBatch, setActiveBatch] = useState(null);
  const [retryingIds, setRetryingIds] = useState({});

  const [selectedInvoice, setSelectedInvoice] = useState(null);
  const [detailLoading, setDetailLoading] = useState(false);
  const [detailError, setDetailError] = useState("");

  const fetchInvoices = useCallback(async ({ silent = false } = {}) => {
    if (!silent) {
      setLoadingInvoices(true);
    }
    try {
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), 10000);
      const res = await fetch(`${API_BASE}/api/invoices`, { signal: controller.signal });
      clearTimeout(timer);

      if (!res.ok) {
        throw new Error(`Backend responded with HTTP ${res.status}`);
      }
      const data = await res.json();
      if (!Array.isArray(data)) {
        throw new Error("Unexpected invoice list format returned by backend.");
      }
      setInvoices(data);
      setBackendError("");
    } catch (err) {
      const msg =
        err?.name === "AbortError"
          ? `Timed out connecting to backend at ${API_BASE}.`
          : `Unable to load invoices from ${API_BASE}: ${err?.message || "Network error"}`;
      setBackendError(msg);
    } finally {
      if (!silent) {
        setLoadingInvoices(false);
      }
    }
  }, []);

  useEffect(() => {
    fetchInvoices();
    return () => {
      if (activePollTimerRef.current) {
        clearInterval(activePollTimerRef.current);
      }
    };
  }, [fetchInvoices]);

  const pollBatchUntilDone = useCallback(
    (batchId) => {
      if (activePollTimerRef.current) {
        clearInterval(activePollTimerRef.current);
      }
      let attempts = 0;
      activePollTimerRef.current = setInterval(async () => {
        attempts += 1;
        try {
          const res = await fetch(`${API_BASE}/api/batches/${batchId}`);
          if (res.ok) {
            const batchData = await res.json();
            setActiveBatch(batchData);
            await fetchInvoices({ silent: true });
            if ((batchData.remainingCount ?? 0) === 0 || attempts >= 180) {
              clearInterval(activePollTimerRef.current);
              activePollTimerRef.current = null;
            }
          }
        } catch {
          if (attempts >= 180) {
            clearInterval(activePollTimerRef.current);
            activePollTimerRef.current = null;
          }
        }
      }, 1500);
    },
    [fetchInvoices]
  );

  const handleSelectedFiles = useCallback(
    async (incomingFileList) => {
      if (isUploading) return;
      const rawFiles = Array.from(incomingFileList || []);
      if (rawFiles.length === 0) return;

      setUploadError("");
      setUploadNotice("");

      if (rawFiles.length > MAX_BATCH_FILES) {
        setUploadError(
          `Selected ${rawFiles.length} files. Maximum supported per batch is ${MAX_BATCH_FILES} files.`
        );
        return;
      }

      const validFiles = [];
      const clientRejections = [];

      for (const f of rawFiles) {
        const ext = getExtension(f.name);
        if (!ALLOWED_EXTENSIONS.has(ext)) {
          clientRejections.push(`${f.name}: unsupported extension (.${ext || "none"})`);
          continue;
        }
        if (f.size <= 0) {
          clientRejections.push(`${f.name}: file is empty (0 bytes)`);
          continue;
        }
        if (f.size > MAX_FILE_BYTES) {
          clientRejections.push(`${f.name}: exceeds 10 MB limit`);
          continue;
        }
        validFiles.push(f);
      }

      if (clientRejections.length > 0 && validFiles.length === 0) {
        setUploadError(`No valid files to upload (${clientRejections.slice(0, 3).join("; ")}).`);
        return;
      }

      setIsUploading(true);
      try {
        const batchName = `Desk-Batch-${new Date().toISOString().slice(0, 19)}`;
        const createRes = await fetch(`${API_BASE}/api/batches`, {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ batchName }),
        });
        if (!createRes.ok) {
          throw new Error(`Failed to create upload batch (HTTP ${createRes.status})`);
        }
        const createdBatch = await createRes.json();
        const batchId = createdBatch.batchId;

        let latestBatchStatus = null;
        let uploadedChunks = 0;

        for (let i = 0; i < validFiles.length; i += UPLOAD_CHUNK_SIZE) {
          const chunk = validFiles.slice(i, i + UPLOAD_CHUNK_SIZE);
          uploadedChunks += 1;
          setUploadNotice(
            `Uploading chunk ${uploadedChunks} (${Math.min(i + chunk.length, validFiles.length)} of ${validFiles.length} files) to Batch #${batchId}...`
          );
          const formData = new FormData();
          for (const fileItem of chunk) {
            formData.append("files", fileItem);
          }

          const uploadRes = await fetch(`${API_BASE}/api/batches/${batchId}/files`, {
            method: "POST",
            body: formData,
          });
          if (!uploadRes.ok) {
            throw new Error(`Upload failed on chunk ${uploadedChunks} (HTTP ${uploadRes.status})`);
          }
          latestBatchStatus = await uploadRes.json();
          setActiveBatch(latestBatchStatus);
          await fetchInvoices({ silent: true });
        }

        if (clientRejections.length > 0) {
          setUploadError(
            `Skipped ${clientRejections.length} invalid file(s) before upload: ${clientRejections.slice(0, 3).join("; ")}`
          );
        }
        setUploadNotice(
          `Batch #${batchId} submitted (${validFiles.length} file(s)). Processing & validation running in worker queue.`
        );
        if (latestBatchStatus && (latestBatchStatus.remainingCount ?? 0) > 0) {
          pollBatchUntilDone(batchId);
        }
      } catch (err) {
        setUploadError(err?.message || "Upload failed due to a network or server error.");
      } finally {
        setIsUploading(false);
        if (fileInputRef.current) {
          fileInputRef.current.value = "";
        }
      }
    },
    [isUploading, fetchInvoices, pollBatchUntilDone]
  );

  const handleRetryInvoice = useCallback(
    async (invoiceId) => {
      if (!invoiceId || retryingIds[invoiceId]) return;
      setRetryingIds((prev) => ({ ...prev, [invoiceId]: true }));
      try {
        const res = await fetch(`${API_BASE}/api/invoices/${invoiceId}/retry`, {
          method: "POST",
        });
        if (!res.ok) {
          throw new Error(`Retry failed (HTTP ${res.status})`);
        }
        await fetchInvoices({ silent: true });
        setTimeout(() => fetchInvoices({ silent: true }), 1500);
      } catch (err) {
        setUploadError(err?.message || `Could not retry invoice #${invoiceId}`);
      } finally {
        setRetryingIds((prev) => {
          const next = { ...prev };
          delete next[invoiceId];
          return next;
        });
      }
    },
    [retryingIds, fetchInvoices]
  );

  const handleInspectInvoice = useCallback(async (row) => {
    if (row.isSamplePreview) {
      setSelectedInvoice({
        ...row,
        validationIssues:
          row.validationOutcome === "NEEDS_HUMAN_REVIEW"
            ? [
                {
                  ruleCode: "SAMPLE_PREVIEW_RULE",
                  severity: "WARNING",
                  fieldName: "total_amount",
                  whatWasFound: "Sample preview item demonstrating Needs human review state.",
                  whyItMatters: "Sample preview data is non-live reference only; upload real files to audit.",
                },
              ]
            : [],
      });
      setDetailError("");
      return;
    }

    setDetailLoading(true);
    setDetailError("");
    try {
      const res = await fetch(`${API_BASE}/api/invoices/${row.invoiceId}/extracted`);
      if (!res.ok) {
        throw new Error(`Could not load invoice details (HTTP ${res.status})`);
      }
      const data = await res.json();
      setSelectedInvoice(data);
    } catch (err) {
      setDetailError(err?.message || "Failed to load invoice verification details.");
    } finally {
      setDetailLoading(false);
    }
  }, []);

  const displayedSource = showSamplePreview ? SAMPLE_DEMO_INVOICES : invoices;

  const summaryCounts = useMemo(() => {
    let total = displayedSource.length;
    let queuedOrProcessing = 0;
    let needsReview = 0;
    let noIssues = 0;
    let failed = 0;

    for (const inv of displayedSource) {
      const st = inv.processingStatus;
      const out = inv.validationOutcome;
      if (st === "FAILED" || out === "FAILED") {
        failed += 1;
      } else if (["QUEUED", "PROCESSING", "TEXT_EXTRACTED", "FIELDS_EXTRACTED"].includes(st) || out === "PENDING") {
        queuedOrProcessing += 1;
      } else if (out === "NEEDS_HUMAN_REVIEW") {
        needsReview += 1;
      } else if (out === "NO_ISSUES_DETECTED") {
        noIssues += 1;
      }
    }

    return { total, queuedOrProcessing, needsReview, noIssues, failed };
  }, [displayedSource]);

  const vendorOptions = useMemo(() => {
    const names = new Set();
    for (const inv of displayedSource) {
      if (inv.vendorName && inv.vendorName.trim()) {
        names.add(inv.vendorName.trim());
      }
    }
    return Array.from(names).sort((a, b) => a.localeCompare(b));
  }, [displayedSource]);

  const filteredInvoices = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    return displayedSource.filter((inv) => {
      if (statusFilter !== "ALL") {
        const st = inv.processingStatus;
        const out = inv.validationOutcome;
        if (statusFilter === "QUEUED_PROCESSING") {
          const isActive =
            (["QUEUED", "PROCESSING", "TEXT_EXTRACTED", "FIELDS_EXTRACTED"].includes(st) || out === "PENDING") &&
            st !== "FAILED";
          if (!isActive) return false;
        } else if (statusFilter === "FAILED") {
          if (st !== "FAILED" && out !== "FAILED") return false;
        } else if (out !== statusFilter) {
          return false;
        }
      }

      if (currencyFilter !== "ALL" && (inv.currency || "") !== currencyFilter) {
        return false;
      }

      if (vendorFilter !== "ALL" && (inv.vendorName || "").trim() !== vendorFilter) {
        return false;
      }

      if (dateFilter && String(inv.invoiceDate || "") !== dateFilter) {
        return false;
      }

      if (q) {
        const hay = [
          inv.vendorName,
          inv.invoiceNumber,
          inv.poNumber,
          inv.originalFilename,
          String(inv.invoiceId ?? ""),
        ]
          .filter(Boolean)
          .join(" ")
          .toLowerCase();
        if (!hay.includes(q)) return false;
      }

      return true;
    });
  }, [displayedSource, searchQuery, statusFilter, currencyFilter, vendorFilter, dateFilter]);

  const resetFilters = () => {
    setSearchQuery("");
    setStatusFilter("ALL");
    setCurrencyFilter("ALL");
    setVendorFilter("ALL");
    setDateFilter("");
  };

  return (
    <div style={{ minHeight: "100vh", backgroundColor: "var(--bg-canvas)", color: "var(--text-primary)" }}>
      <header
        style={{
          backgroundColor: "var(--bg-surface)",
          borderBottom: "1px solid var(--border-hairline)",
          padding: "20px 24px",
        }}
      >
        <div
          style={{
            maxWidth: "1360px",
            margin: "0 auto",
            display: "flex",
            flexWrap: "wrap",
            alignItems: "center",
            justifyContent: "space-between",
            gap: "12px",
          }}
        >
          <div>
            <h1 style={{ margin: 0, fontSize: "24px", fontWeight: 600, letterSpacing: "-0.02em" }}>
              The Invoice That Almost Got Paid
            </h1>
            <p style={{ margin: "4px 0 0", fontSize: "13px", color: "var(--text-secondary)" }}>
              SmartDocs Pre-Payment Verification Desk — Multi-currency (INR ₹ / USD $) extraction &amp; arithmetic audit before human review
            </p>
          </div>

          <div style={{ display: "flex", alignItems: "center", gap: "10px", flexWrap: "wrap" }}>
            <span
              style={{
                backgroundColor: "var(--bg-subtle)",
                border: "1px solid var(--border-hairline)",
                borderRadius: "999px",
                padding: "6px 12px",
                fontSize: "12px",
                fontWeight: 500,
              }}
            >
              Verification Only — No Payments Executed
            </span>
            <button
              type="button"
              onClick={() => {
                setShowSamplePreview((prev) => !prev);
                setSelectedInvoice(null);
              }}
              style={{
                backgroundColor: showSamplePreview ? "var(--accent-primary)" : "var(--bg-surface)",
                color: showSamplePreview ? "#FFFFFF" : "var(--text-primary)",
                border: "1px solid var(--border-hairline)",
                borderRadius: "6px",
                padding: "6px 12px",
                fontSize: "12px",
                fontWeight: 500,
                cursor: "pointer",
              }}
            >
              {showSamplePreview ? "Back to Live Backend Data" : "Sample Preview"}
            </button>
            <button
              type="button"
              onClick={() => fetchInvoices()}
              disabled={loadingInvoices}
              style={{
                backgroundColor: "var(--bg-surface)",
                color: "var(--text-primary)",
                border: "1px solid var(--border-hairline)",
                borderRadius: "6px",
                padding: "6px 12px",
                fontSize: "12px",
                fontWeight: 500,
                display: "inline-flex",
                alignItems: "center",
                gap: "6px",
                cursor: "pointer",
              }}
            >
              <RefreshCw size={14} />
              Refresh Ledger
            </button>
          </div>
        </div>
      </header>

      <main style={{ maxWidth: "1360px", margin: "0 auto", padding: "24px", display: "grid", gap: "20px" }}>
        {showSamplePreview && (
          <div
            style={{
              backgroundColor: "var(--status-review-bg)",
              color: "var(--status-review-fg)",
              border: "1px solid #F59E0B",
              borderRadius: "8px",
              padding: "10px 14px",
              fontSize: "13px",
              fontWeight: 500,
            }}
          >
            Sample Preview Mode — Displaying static sample items only. Switch back to Live Backend Data to view real database records.
          </div>
        )}

        {backendError && !showSamplePreview && (
          <div
            style={{
              backgroundColor: "var(--status-failed-bg)",
              color: "var(--status-failed-fg)",
              border: "1px solid #FCA5A5",
              borderRadius: "8px",
              padding: "12px 16px",
              display: "flex",
              alignItems: "center",
              justifyContent: "space-between",
              gap: "12px",
            }}
          >
            <div style={{ display: "flex", alignItems: "center", gap: "8px" }}>
              <AlertTriangle size={18} />
              <span>{backendError}</span>
            </div>
            <button
              type="button"
              onClick={() => fetchInvoices()}
              style={{
                backgroundColor: "#FFFFFF",
                color: "var(--status-failed-fg)",
                border: "1px solid #FCA5A5",
                borderRadius: "6px",
                padding: "6px 12px",
                fontSize: "12px",
                fontWeight: 600,
                cursor: "pointer",
              }}
            >
              Retry Connection
            </button>
          </div>
        )}

        {/* 5 KPI Summary Cards */}
        <section
          aria-label="Invoice Summary"
          style={{
            display: "grid",
            gridTemplateColumns: "repeat(auto-fit, minmax(180px, 1fr))",
            gap: "12px",
          }}
        >
          {[
            { key: "ALL", label: "Total Invoices", value: summaryCounts.total },
            { key: "QUEUED_PROCESSING", label: "Queued / Processing", value: summaryCounts.queuedOrProcessing },
            { key: "NEEDS_HUMAN_REVIEW", label: "Needs Human Review", value: summaryCounts.needsReview },
            { key: "NO_ISSUES_DETECTED", label: "No Issues Detected", value: summaryCounts.noIssues },
            { key: "FAILED", label: "Failed", value: summaryCounts.failed },
          ].map((card) => {
            const active = statusFilter === card.key;
            return (
              <button
                key={card.key}
                type="button"
                onClick={() => setStatusFilter(card.key)}
                style={{
                  textAlign: "left",
                  backgroundColor: "var(--bg-surface)",
                  border: active ? "2px solid var(--accent-primary)" : "1px solid var(--border-hairline)",
                  borderRadius: "8px",
                  padding: "14px 16px",
                  cursor: "pointer",
                }}
              >
                <div style={{ fontSize: "12px", color: "var(--text-secondary)", fontWeight: 500 }}>{card.label}</div>
                <div className="mono-num" style={{ fontSize: "24px", fontWeight: 600, marginTop: "4px" }}>
                  {card.value}
                </div>
              </button>
            );
          })}
        </section>

        {/* Bulk Upload Dropzone */}
        <section
          aria-label="Bulk Invoice Upload"
          onDragOver={(e) => {
            e.preventDefault();
            setIsDragging(true);
          }}
          onDragLeave={() => setIsDragging(false)}
          onDrop={(e) => {
            e.preventDefault();
            setIsDragging(false);
            handleSelectedFiles(e.dataTransfer?.files);
          }}
          style={{
            backgroundColor: isDragging ? "#E8EEF5" : "var(--bg-surface)",
            border: isDragging ? "2px dashed var(--accent-primary)" : "1px dashed #B8B2A6",
            borderRadius: "8px",
            padding: "24px",
            textAlign: "center",
          }}
        >
          <input
            ref={fileInputRef}
            type="file"
            multiple
            accept=".pdf,.png,.jpg,.jpeg,application/pdf,image/png,image/jpeg"
            style={{ display: "none" }}
            onChange={(e) => handleSelectedFiles(e.target.files)}
          />

          <div style={{ display: "inline-flex", alignItems: "center", gap: "8px", fontWeight: 600, fontSize: "16px" }}>
            <FolderUp size={20} color="#1E3A5F" />
            <span>Bulk Invoice Upload (Select 1 to 300 Files in One Action)</span>
          </div>

          <p style={{ margin: "6px auto 14px", maxWidth: "680px", fontSize: "13px", color: "var(--text-secondary)" }}>
            Drag &amp; drop PDF, PNG, JPG, or JPEG files (max 10 MB each) or pick up to 300 files at once. Large batches upload in steady chunks of {UPLOAD_CHUNK_SIZE} files so the desk stays responsive.
          </p>

          <button
            type="button"
            disabled={isUploading}
            onClick={() => fileInputRef.current?.click()}
            style={{
              backgroundColor: "var(--accent-primary)",
              color: "#FFFFFF",
              border: "none",
              borderRadius: "6px",
              padding: "10px 18px",
              fontSize: "13px",
              fontWeight: 600,
              display: "inline-flex",
              alignItems: "center",
              gap: "8px",
              cursor: isUploading ? "not-allowed" : "pointer",
            }}
          >
            {isUploading ? <Loader2 size={15} /> : <FileSpreadsheet size={15} />}
            <span>{isUploading ? "Uploading Batch..." : "Select Invoice Files"}</span>
          </button>

          {uploadNotice && (
            <div style={{ marginTop: "12px", fontSize: "13px", color: "var(--status-queue-fg)", fontWeight: 500 }}>
              {uploadNotice}
            </div>
          )}
          {uploadError && (
            <div style={{ marginTop: "10px", fontSize: "13px", color: "var(--status-failed-fg)", fontWeight: 500 }}>
              {uploadError}
            </div>
          )}

          {activeBatch && (
            <div
              style={{
                marginTop: "16px",
                backgroundColor: "var(--bg-subtle)",
                border: "1px solid var(--border-hairline)",
                borderRadius: "6px",
                padding: "12px 14px",
                textAlign: "left",
                fontSize: "12px",
              }}
            >
              <div style={{ display: "flex", flexWrap: "wrap", justifyContent: "space-between", gap: "8px", fontWeight: 600 }}>
                <span>
                  Batch #{activeBatch.batchId} ({activeBatch.batchName}) — State: {activeBatch.status}
                </span>
                <span className="mono-num">
                  Selected: {activeBatch.selectedCount ?? 0} | Processed: {activeBatch.processedCount ?? 0} | Needs Review:{" "}
                  {activeBatch.needsReviewCount ?? 0} | No Issues: {activeBatch.noIssuesCount ?? 0} | Failed:{" "}
                  {activeBatch.failedCount ?? 0} | Remaining: {activeBatch.remainingCount ?? 0}
                </span>
              </div>
            </div>
          )}
        </section>

        {/* Ledger Table & Filters */}
        <section
          aria-label="Invoice Verification Ledger"
          style={{
            backgroundColor: "var(--bg-surface)",
            border: "1px solid var(--border-hairline)",
            borderRadius: "8px",
            padding: "18px",
          }}
        >
          <div
            style={{
              display: "flex",
              flexWrap: "wrap",
              alignItems: "center",
              justifyContent: "space-between",
              gap: "12px",
              marginBottom: "14px",
            }}
          >
            <div>
              <h2 style={{ margin: 0, fontSize: "16px", fontWeight: 600 }}>Invoice Verification Ledger</h2>
              <div className="mono-num" style={{ fontSize: "12px", color: "var(--text-secondary)" }}>
                Showing {filteredInvoices.length} of {displayedSource.length} invoices
              </div>
            </div>

            <div style={{ display: "flex", flexWrap: "wrap", gap: "8px", alignItems: "center" }}>
              <div style={{ position: "relative" }}>
                <Search
                  size={14}
                  style={{ position: "absolute", left: "10px", top: "50%", transform: "translateY(-50%)", color: "#71717A" }}
                />
                <input
                  type="text"
                  value={searchQuery}
                  onChange={(e) => setSearchQuery(e.target.value)}
                  placeholder="Search vendor, invoice #, filename..."
                  style={{
                    padding: "7px 10px 7px 30px",
                    borderRadius: "6px",
                    border: "1px solid var(--border-hairline)",
                    fontSize: "13px",
                    minWidth: "220px",
                  }}
                />
              </div>

              <select
                aria-label="Filter by outcome"
                value={statusFilter}
                onChange={(e) => setStatusFilter(e.target.value)}
                style={{ padding: "7px 10px", borderRadius: "6px", border: "1px solid var(--border-hairline)", fontSize: "13px" }}
              >
                <option value="ALL">All Outcomes</option>
                <option value="QUEUED_PROCESSING">Queued / Processing</option>
                <option value="NO_ISSUES_DETECTED">No Issues Detected</option>
                <option value="NEEDS_HUMAN_REVIEW">Needs Human Review</option>
                <option value="FAILED">Processing Failed</option>
              </select>

              <select
                aria-label="Filter by currency"
                value={currencyFilter}
                onChange={(e) => setCurrencyFilter(e.target.value)}
                style={{ padding: "7px 10px", borderRadius: "6px", border: "1px solid var(--border-hairline)", fontSize: "13px" }}
              >
                <option value="ALL">All Currencies</option>
                <option value="INR">INR (₹)</option>
                <option value="USD">USD ($)</option>
              </select>

              <select
                aria-label="Filter by vendor"
                value={vendorFilter}
                onChange={(e) => setVendorFilter(e.target.value)}
                style={{ padding: "7px 10px", borderRadius: "6px", border: "1px solid var(--border-hairline)", fontSize: "13px" }}
              >
                <option value="ALL">All Vendors</option>
                {vendorOptions.map((v) => (
                  <option key={v} value={v}>
                    {v}
                  </option>
                ))}
              </select>

              <input
                type="date"
                aria-label="Filter by invoice date"
                value={dateFilter}
                onChange={(e) => setDateFilter(e.target.value)}
                style={{ padding: "6px 10px", borderRadius: "6px", border: "1px solid var(--border-hairline)", fontSize: "13px" }}
              />

              <button
                type="button"
                onClick={resetFilters}
                style={{
                  padding: "7px 10px",
                  borderRadius: "6px",
                  border: "1px solid var(--border-hairline)",
                  backgroundColor: "var(--bg-subtle)",
                  fontSize: "12px",
                  fontWeight: 500,
                  cursor: "pointer",
                }}
              >
                Reset
              </button>
            </div>
          </div>

          {loadingInvoices && !showSamplePreview ? (
            <div style={{ padding: "28px", textAlign: "center", color: "var(--text-secondary)" }}>
              Loading invoices from backend...
            </div>
          ) : filteredInvoices.length === 0 ? (
            <div style={{ padding: "32px", textAlign: "center", color: "var(--text-secondary)" }}>
              <FileText size={24} style={{ margin: "0 auto 8px", opacity: 0.7 }} />
              <div style={{ fontWeight: 500 }}>No matching invoices found.</div>
              <div style={{ fontSize: "12px", marginTop: "4px" }}>
                Upload an invoice above or reset active search/status filters.
              </div>
            </div>
          ) : (
            <div style={{ overflowX: "auto" }}>
              <table style={{ width: "100%", borderCollapse: "collapse", fontSize: "13px" }}>
                <thead>
                  <tr style={{ backgroundColor: "var(--bg-subtle)", textAlign: "left", borderBottom: "1px solid var(--border-hairline)" }}>
                    <th style={{ padding: "10px 12px" }}>Verification Outcome</th>
                    <th style={{ padding: "10px 12px" }}>Vendor / File</th>
                    <th style={{ padding: "10px 12px" }}>Invoice #</th>
                    <th style={{ padding: "10px 12px" }}>Invoice Date</th>
                    <th style={{ padding: "10px 12px" }}>Currency</th>
                    <th style={{ padding: "10px 12px", textAlign: "right" }}>Total Due</th>
                    <th style={{ padding: "10px 12px" }}>Review Status</th>
                    <th style={{ padding: "10px 12px" }}>Payment Status</th>
                    <th style={{ padding: "10px 12px", textAlign: "right" }}>Actions</th>
                  </tr>
                </thead>
                <tbody>
                  {filteredInvoices.map((inv) => {
                    const badge = formatOutcomeBadge(inv.validationOutcome, inv.processingStatus);
                    const isFailed = inv.processingStatus === "FAILED" || inv.validationOutcome === "FAILED";
                    return (
                      <tr
                        key={inv.invoiceId}
                        style={{ borderBottom: "1px solid var(--border-hairline)" }}
                      >
                        <td style={{ padding: "10px 12px" }}>
                          <span
                            style={{
                              display: "inline-flex",
                              alignItems: "center",
                              gap: "5px",
                              backgroundColor: badge.bg,
                              color: badge.fg,
                              borderRadius: "999px",
                              padding: "3px 9px",
                              fontSize: "12px",
                              fontWeight: 500,
                            }}
                          >
                            {inv.validationOutcome === "NO_ISSUES_DETECTED" ? (
                              <CheckCircle2 size={13} />
                            ) : isFailed ? (
                              <ShieldAlert size={13} />
                            ) : (
                              <AlertTriangle size={13} />
                            )}
                            <span>{badge.label}</span>
                          </span>
                        </td>
                        <td style={{ padding: "10px 12px" }}>
                          <div style={{ fontWeight: 600 }}>{inv.vendorName || "Unextracted / Unknown Vendor"}</div>
                          <div className="mono-num" style={{ fontSize: "11px", color: "var(--text-secondary)" }}>
                            #{inv.invoiceId} · {inv.originalFilename}
                          </div>
                        </td>
                        <td className="mono-num" style={{ padding: "10px 12px" }}>
                          {inv.invoiceNumber || "—"}
                        </td>
                        <td className="mono-num" style={{ padding: "10px 12px" }}>
                          {inv.invoiceDate || "—"}
                        </td>
                        <td className="mono-num" style={{ padding: "10px 12px" }}>
                          {inv.currency || "—"}
                        </td>
                        <td className="mono-num" style={{ padding: "10px 12px", textAlign: "right", fontWeight: 600 }}>
                          {formatMoney(inv.totalAmount, inv.currency)}
                        </td>
                        <td style={{ padding: "10px 12px" }}>{formatReviewStatus(inv.reviewStatus)}</td>
                        <td style={{ padding: "10px 12px", color: "var(--text-secondary)" }}>
                          External — Not Connected
                        </td>
                        <td style={{ padding: "10px 12px", textAlign: "right", whiteSpace: "nowrap" }}>
                          <button
                            type="button"
                            onClick={() => handleInspectInvoice(inv)}
                            style={{
                              backgroundColor: "var(--bg-surface)",
                              border: "1px solid var(--border-hairline)",
                              borderRadius: "6px",
                              padding: "5px 10px",
                              fontSize: "12px",
                              fontWeight: 500,
                              cursor: "pointer",
                              marginRight: isFailed && !inv.isSamplePreview ? "6px" : "0",
                            }}
                          >
                            Inspect
                          </button>
                          {isFailed && !inv.isSamplePreview && (
                            <button
                              type="button"
                              disabled={Boolean(retryingIds[inv.invoiceId])}
                              onClick={() => handleRetryInvoice(inv.invoiceId)}
                              style={{
                                backgroundColor: "var(--accent-primary)",
                                color: "#FFFFFF",
                                border: "none",
                                borderRadius: "6px",
                                padding: "5px 10px",
                                fontSize: "12px",
                                fontWeight: 500,
                                display: "inline-flex",
                                alignItems: "center",
                                gap: "4px",
                                cursor: "pointer",
                              }}
                            >
                              <RotateCcw size={12} />
                              <span>{retryingIds[inv.invoiceId] ? "Retrying..." : "Retry"}</span>
                            </button>
                          )}
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}
        </section>

        {/* Inspection Drawer / Panel */}
        {(selectedInvoice || detailLoading || detailError) && (
          <section
            aria-label="Invoice Verification Detail"
            style={{
              backgroundColor: "var(--bg-surface)",
              border: "1px solid var(--border-hairline)",
              borderRadius: "8px",
              padding: "18px",
            }}
          >
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: "12px" }}>
              <h3 style={{ margin: 0, fontSize: "16px", fontWeight: 600 }}>
                {selectedInvoice
                  ? `Invoice #${selectedInvoice.invoiceId} — ${selectedInvoice.originalFilename || "Details"}`
                  : "Invoice Verification Details"}
              </h3>
              <button
                type="button"
                aria-label="Close details"
                onClick={() => {
                  setSelectedInvoice(null);
                  setDetailError("");
                }}
                style={{
                  backgroundColor: "transparent",
                  border: "1px solid var(--border-hairline)",
                  borderRadius: "6px",
                  padding: "4px 8px",
                  cursor: "pointer",
                }}
              >
                <X size={15} />
              </button>
            </div>

            {detailLoading && <div style={{ color: "var(--text-secondary)" }}>Loading extracted fields &amp; findings...</div>}
            {detailError && <div style={{ color: "var(--status-failed-fg)" }}>{detailError}</div>}

            {selectedInvoice && !detailLoading && (
              <div style={{ display: "grid", gap: "12px" }}>
                <div style={{ display: "flex", flexWrap: "wrap", gap: "12px", fontSize: "12px", color: "var(--text-secondary)" }}>
                  <span>Processing: <strong>{selectedInvoice.processingStatus}</strong></span>
                  <span>Extraction Source: <strong>{selectedInvoice.extractionSource || "N/A"}</strong></span>
                  <span>Outcome: <strong>{selectedInvoice.validationOutcomeLabel || selectedInvoice.validationOutcome}</strong></span>
                  <span>Review Status: <strong>{formatReviewStatus(selectedInvoice.reviewStatus)}</strong></span>
                  <span>Payment Status: <strong>External — Not Connected</strong></span>
                </div>

                {selectedInvoice.errorMessage && (
                  <div
                    style={{
                      backgroundColor: "var(--status-failed-bg)",
                      color: "var(--status-failed-fg)",
                      padding: "10px 12px",
                      borderRadius: "6px",
                      fontSize: "13px",
                    }}
                  >
                    {selectedInvoice.errorMessage}
                  </div>
                )}

                <div>
                  <div style={{ fontWeight: 600, marginBottom: "6px" }}>
                    Validation Findings ({(selectedInvoice.validationIssues || []).length})
                  </div>
                  {(selectedInvoice.validationIssues || []).length === 0 ? (
                    <div style={{ fontSize: "13px", color: "var(--status-clear-fg)" }}>
                      No deterministic rule issues recorded (requires human review before payment handoff).
                    </div>
                  ) : (
                    <div style={{ display: "grid", gap: "8px" }}>
                      {selectedInvoice.validationIssues.map((issue, idx) => (
                        <div
                          key={issue.id ?? idx}
                          style={{
                            backgroundColor: "var(--bg-subtle)",
                            border: "1px solid var(--border-hairline)",
                            borderRadius: "6px",
                            padding: "10px 12px",
                            fontSize: "13px",
                          }}
                        >
                          <div style={{ fontWeight: 600 }}>
                            [{issue.severity || "WARNING"}] {issue.ruleCode} {issue.fieldName ? `(${issue.fieldName})` : ""}
                          </div>
                          <div style={{ marginTop: "4px" }}>What was found: {issue.whatWasFound}</div>
                          <div style={{ marginTop: "2px", color: "var(--text-secondary)" }}>
                            Why it matters: {issue.whyItMatters}
                          </div>
                        </div>
                      ))}
                    </div>
                  )}
                </div>
              </div>
            )}
          </section>
        )}
      </main>
    </div>
  );
}