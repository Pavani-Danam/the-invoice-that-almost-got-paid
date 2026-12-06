import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  AlertTriangle,
  CheckCircle2,
  FileSpreadsheet,
  FileText,
  FolderUp,
  Loader2,
  Plus,
  RefreshCw,
  RotateCcw,
  Save,
  Search,
  ShieldAlert,
  Trash2,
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
  if (amount === null || amount === undefined || amount === "" || Number.isNaN(Number(amount))) {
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
  if (status === "CLEARED_FOR_HANDOFF") return "Cleared for Payment Handoff";
  if (status === "HELD_FOR_REVIEW") return "Hold / Needs Vendor Clarification";
  if (status === "REJECTED") return "Rejected";
  return status.replace(/_/g, " ");
}

function buildEditFormState(detail) {
  const f = detail?.extractedFields || {};
  const items = Array.isArray(detail?.lineItems) ? detail.lineItems : [];
  return {
    vendorName: f.vendorName ?? detail?.vendorName ?? "",
    invoiceNumber: f.invoiceNumber ?? detail?.invoiceNumber ?? "",
    invoiceDate: f.invoiceDate ? String(f.invoiceDate).slice(0, 10) : detail?.invoiceDate ? String(detail.invoiceDate).slice(0, 10) : "",
    dueDate: f.dueDate ? String(f.dueDate).slice(0, 10) : detail?.dueDate ? String(detail.dueDate).slice(0, 10) : "",
    currency: f.currency ?? detail?.currency ?? "",
    poNumber: f.poNumber ?? detail?.poNumber ?? "",
    subtotal: f.subtotal !== null && f.subtotal !== undefined ? String(f.subtotal) : detail?.subtotal !== null && detail?.subtotal !== undefined ? String(detail.subtotal) : "",
    taxAmount: f.taxAmount !== null && f.taxAmount !== undefined ? String(f.taxAmount) : detail?.taxAmount !== null && detail?.taxAmount !== undefined ? String(detail.taxAmount) : "",
    discountAmount: f.discountAmount !== null && f.discountAmount !== undefined ? String(f.discountAmount) : detail?.discountAmount !== null && detail?.discountAmount !== undefined ? String(detail.discountAmount) : "",
    totalAmount: f.totalAmount !== null && f.totalAmount !== undefined ? String(f.totalAmount) : detail?.totalAmount !== null && detail?.totalAmount !== undefined ? String(detail.totalAmount) : "",
    lineItems: items.map((li, idx) => ({
      lineNumber: li.lineNumber ?? idx + 1,
      description: li.description ?? "",
      quantity: li.quantity !== null && li.quantity !== undefined ? String(li.quantity) : "",
      unitPrice: li.unitPrice !== null && li.unitPrice !== undefined ? String(li.unitPrice) : "",
      lineAmount: li.lineAmount !== null && li.lineAmount !== undefined ? String(li.lineAmount) : "",
    })),
  };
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
  const [editForm, setEditForm] = useState(null);
  const [detailLoading, setDetailLoading] = useState(false);
  const [detailError, setDetailError] = useState("");
  const [savingEdits, setSavingEdits] = useState(false);
  const [editSaveMessage, setEditSaveMessage] = useState("");
  const [editSaveError, setEditSaveError] = useState("");

  const [reviewerName, setReviewerName] = useState("");
  const [reviewDecisionChoice, setReviewDecisionChoice] = useState("CLEARED_FOR_HANDOFF");
  const [reviewNotes, setReviewNotes] = useState("");
  const [submittingReview, setSubmittingReview] = useState(false);
  const [reviewMessage, setReviewMessage] = useState("");
  const [reviewError, setReviewError] = useState("");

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
    setEditSaveMessage("");
    setEditSaveError("");
    setReviewMessage("");
    setReviewError("");
    setDetailError("");

    if (row.isSamplePreview) {
      const sampleDetail = {
        ...row,
        extractedFields: {
          vendorName: row.vendorName,
          invoiceNumber: row.invoiceNumber,
          invoiceDate: row.invoiceDate,
          dueDate: null,
          currency: row.currency,
          poNumber: null,
          subtotal: row.totalAmount,
          taxAmount: null,
          discountAmount: null,
          totalAmount: row.totalAmount,
        },
        lineItems: [],
        missingFields: [],
        uncertainOrConflictingFields: [],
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
        reviewDecisions: [],
      };
      setSelectedInvoice(sampleDetail);
      setEditForm(buildEditFormState(sampleDetail));
      return;
    }

    setDetailLoading(true);
    try {
      const res = await fetch(`${API_BASE}/api/invoices/${row.invoiceId}/extracted`);
      if (!res.ok) {
        throw new Error(`Could not load invoice details (HTTP ${res.status})`);
      }
      const data = await res.json();
      setSelectedInvoice(data);
      setEditForm(buildEditFormState(data));
      if (data.reviewStatus && data.reviewStatus !== "NOT_REVIEWED") {
        setReviewDecisionChoice(data.reviewStatus);
      } else {
        setReviewDecisionChoice("CLEARED_FOR_HANDOFF");
      }
      setReviewNotes("");
    } catch (err) {
      setDetailError(err?.message || "Failed to load invoice verification details.");
    } finally {
      setDetailLoading(false);
    }
  }, []);

  const handleSaveCorrections = async (e) => {
    e.preventDefault();
    if (!selectedInvoice || !editForm || savingEdits) return;
    if (selectedInvoice.isSamplePreview) {
      setEditSaveError("Sample preview items are read-only. Switch to Live Backend Data to edit persisted invoices.");
      return;
    }

    setSavingEdits(true);
    setEditSaveMessage("");
    setEditSaveError("");
    try {
      const payload = {
        vendorName: editForm.vendorName,
        invoiceNumber: editForm.invoiceNumber,
        invoiceDate: editForm.invoiceDate || null,
        dueDate: editForm.dueDate || null,
        currency: editForm.currency || null,
        poNumber: editForm.poNumber || null,
        subtotal: editForm.subtotal === "" ? null : editForm.subtotal,
        taxAmount: editForm.taxAmount === "" ? null : editForm.taxAmount,
        discountAmount: editForm.discountAmount === "" ? null : editForm.discountAmount,
        totalAmount: editForm.totalAmount === "" ? null : editForm.totalAmount,
        lineItems: editForm.lineItems.map((li, idx) => ({
          lineNumber: idx + 1,
          description: li.description,
          quantity: li.quantity === "" ? null : li.quantity,
          unitPrice: li.unitPrice === "" ? null : li.unitPrice,
          lineAmount: li.lineAmount === "" ? null : li.lineAmount,
        })),
      };

      const res = await fetch(`${API_BASE}/api/invoices/${selectedInvoice.invoiceId}`, {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload),
      });
      const body = await res.json();
      if (!res.ok) {
        throw new Error(body?.error || `Failed to save edits (HTTP ${res.status})`);
      }

      setSelectedInvoice(body);
      setEditForm(buildEditFormState(body));
      setEditSaveMessage("Extracted fields saved and re-validated deterministically on backend.");
      await fetchInvoices({ silent: true });
    } catch (err) {
      setEditSaveError(`${err?.message || "Save failed."} Your edits are preserved—fix the value or retry.`);
    } finally {
      setSavingEdits(false);
    }
  };

  const handleRecordReview = async (e) => {
    e.preventDefault();
    if (!selectedInvoice || submittingReview) return;
    if (selectedInvoice.isSamplePreview) {
      setReviewError("Sample preview items cannot record persisted review decisions.");
      return;
    }

    setSubmittingReview(true);
    setReviewMessage("");
    setReviewError("");
    try {
      const res = await fetch(`${API_BASE}/api/invoices/${selectedInvoice.invoiceId}/review`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          decision: reviewDecisionChoice,
          reviewerName: reviewerName.trim(),
          notes: reviewNotes.trim(),
        }),
      });
      const body = await res.json();
      if (!res.ok) {
        throw new Error(body?.error || `Failed to record review decision (HTTP ${res.status})`);
      }

      setSelectedInvoice(body);
      setReviewMessage("Human review decision recorded.");
      setReviewNotes("");
      await fetchInvoices({ silent: true });
    } catch (err) {
      setReviewError(`${err?.message || "Could not record review decision."} Your inputs are preserved—retry.`);
    } finally {
      setSubmittingReview(false);
    }
  };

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

  const detailFields = selectedInvoice?.extractedFields || {};
  const missingList = Array.isArray(selectedInvoice?.missingFields) ? selectedInvoice.missingFields : [];
  const uncertainList = Array.isArray(selectedInvoice?.uncertainOrConflictingFields)
    ? selectedInvoice.uncertainOrConflictingFields
    : [];
  const issuesList = Array.isArray(selectedInvoice?.validationIssues) ? selectedInvoice.validationIssues : [];
  const reviewHistory = Array.isArray(selectedInvoice?.reviewDecisions) ? selectedInvoice.reviewDecisions : [];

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
                      <tr key={inv.invoiceId} style={{ borderBottom: "1px solid var(--border-hairline)" }}>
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

        {(selectedInvoice || detailLoading || detailError) && (
          <section
            aria-label="Invoice Detail and Human Review Workbench"
            style={{
              backgroundColor: "var(--bg-surface)",
              border: "1px solid var(--border-hairline)",
              borderRadius: "8px",
              padding: "20px",
            }}
          >
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: "14px" }}>
              <div>
                <h3 style={{ margin: 0, fontSize: "18px", fontWeight: 600 }}>
                  {selectedInvoice
                    ? `Invoice #${selectedInvoice.invoiceId} — ${selectedInvoice.originalFilename || "Verification Dossier"}`
                    : "Invoice Verification Dossier"}
                </h3>
                <div style={{ display: "flex", flexWrap: "wrap", gap: "14px", fontSize: "12px", color: "var(--text-secondary)", marginTop: "4px" }}>
                  <span>Processing Status: <strong>{selectedInvoice?.processingStatus || "—"}</strong></span>
                  <span>Validation Outcome: <strong>{selectedInvoice?.validationOutcomeLabel || selectedInvoice?.validationOutcome || "—"}</strong></span>
                  <span>Human Review Status: <strong>{formatReviewStatus(selectedInvoice?.reviewStatus)}</strong></span>
                  <span>Payment Status: <strong>External — Not Connected</strong></span>
                  <span>Extraction Source: <strong>{selectedInvoice?.extractionSource || "Not recorded"}</strong></span>
                </div>
              </div>
              <button
                type="button"
                aria-label="Close details"
                onClick={() => {
                  setSelectedInvoice(null);
                  setEditForm(null);
                  setDetailError("");
                }}
                style={{
                  backgroundColor: "transparent",
                  border: "1px solid var(--border-hairline)",
                  borderRadius: "6px",
                  padding: "5px 9px",
                  cursor: "pointer",
                }}
              >
                <X size={16} />
              </button>
            </div>

            {detailLoading && <div style={{ color: "var(--text-secondary)" }}>Loading stored invoice fields and findings...</div>}
            {detailError && <div style={{ color: "var(--status-failed-fg)" }}>{detailError}</div>}

            {selectedInvoice && !detailLoading && editForm && (
              <div
                style={{
                  display: "grid",
                  gridTemplateColumns: "repeat(auto-fit, minmax(340px, 1fr))",
                  gap: "20px",
                  alignItems: "start",
                }}
              >
                {/* Left Column: Validation Findings, Missing/Uncertain Notes & Human Review Decision */}
                <div style={{ display: "grid", gap: "16px" }}>
                  <div style={{ backgroundColor: "var(--bg-subtle)", border: "1px solid var(--border-hairline)", borderRadius: "8px", padding: "14px" }}>
                    <div style={{ fontWeight: 600, fontSize: "14px", marginBottom: "8px" }}>
                      Validation Findings &amp; Warnings ({issuesList.length})
                    </div>

                    {missingList.length > 0 && (
                      <div style={{ marginBottom: "8px", fontSize: "12px", color: "var(--status-review-fg)" }}>
                        <strong>Missing extracted fields:</strong> {missingList.join(", ")}
                      </div>
                    )}
                    {uncertainList.length > 0 && (
                      <div style={{ marginBottom: "8px", fontSize: "12px", color: "var(--status-review-fg)" }}>
                        <strong>Uncertain / conflicting notes:</strong> {uncertainList.join(" | ")}
                      </div>
                    )}

                    {issuesList.length === 0 ? (
                      <div style={{ fontSize: "13px", color: "var(--status-clear-fg)" }}>
                        No deterministic rule findings recorded. Human review is still required before any external payment handoff.
                      </div>
                    ) : (
                      <div style={{ display: "grid", gap: "8px" }}>
                        {issuesList.map((issue, idx) => (
                          <div
                            key={issue.id ?? idx}
                            style={{
                              backgroundColor: "var(--bg-surface)",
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

                  {/* Human Review Decision Form */}
                  <form
                    onSubmit={handleRecordReview}
                    style={{
                      backgroundColor: "var(--bg-surface)",
                      border: "1px solid var(--border-hairline)",
                      borderRadius: "8px",
                      padding: "14px",
                      display: "grid",
                      gap: "10px",
                    }}
                  >
                    <div style={{ fontWeight: 600, fontSize: "14px" }}>Human Review Decision</div>
                    <div style={{ fontSize: "12px", color: "var(--text-secondary)" }}>
                      Records a review decision only. No payments are executed or confirmed by this system.
                    </div>

                    <label style={{ display: "grid", gap: "4px", fontSize: "12px", fontWeight: 500 }}>
                      Reviewer Name (Required)
                      <input
                        type="text"
                        value={reviewerName}
                        onChange={(e) => setReviewerName(e.target.value)}
                        placeholder="Enter your name"
                        style={{ padding: "7px 10px", borderRadius: "6px", border: "1px solid var(--border-hairline)", fontSize: "13px" }}
                      />
                    </label>

                    <label style={{ display: "grid", gap: "4px", fontSize: "12px", fontWeight: 500 }}>
                      Decision
                      <select
                        value={reviewDecisionChoice}
                        onChange={(e) => setReviewDecisionChoice(e.target.value)}
                        style={{ padding: "7px 10px", borderRadius: "6px", border: "1px solid var(--border-hairline)", fontSize: "13px" }}
                      >
                        <option value="CLEARED_FOR_HANDOFF">Cleared for Payment Handoff</option>
                        <option value="HELD_FOR_REVIEW">Hold / Needs Vendor Clarification</option>
                        <option value="REJECTED">Reject Invoice</option>
                      </select>
                    </label>

                    <label style={{ display: "grid", gap: "4px", fontSize: "12px", fontWeight: 500 }}>
                      Review Notes {(reviewDecisionChoice === "HELD_FOR_REVIEW" || reviewDecisionChoice === "REJECTED") ? "(Required)" : "(Optional)"}
                      <textarea
                        rows={3}
                        value={reviewNotes}
                        onChange={(e) => setReviewNotes(e.target.value)}
                        placeholder="Document reason for hold, rejection, or handoff..."
                        style={{ padding: "7px 10px", borderRadius: "6px", border: "1px solid var(--border-hairline)", fontSize: "13px", resize: "vertical" }}
                      />
                    </label>

                    {reviewMessage && (
                      <div style={{ fontSize: "12px", color: "var(--status-clear-fg)", fontWeight: 500 }}>{reviewMessage}</div>
                    )}
                    {reviewError && (
                      <div style={{ fontSize: "12px", color: "var(--status-failed-fg)", fontWeight: 500 }}>{reviewError}</div>
                    )}

                    <button
                      type="submit"
                      disabled={submittingReview}
                      style={{
                        backgroundColor: "var(--accent-primary)",
                        color: "#FFFFFF",
                        border: "none",
                        borderRadius: "6px",
                        padding: "8px 14px",
                        fontSize: "13px",
                        fontWeight: 600,
                        cursor: submittingReview ? "not-allowed" : "pointer",
                      }}
                    >
                      {submittingReview ? "Recording..." : "Record Review Decision"}
                    </button>

                    {reviewHistory.length > 0 && (
                      <div style={{ marginTop: "6px", borderTop: "1px solid var(--border-hairline)", paddingTop: "8px", display: "grid", gap: "6px" }}>
                        <div style={{ fontSize: "12px", fontWeight: 600 }}>Recorded Decisions ({reviewHistory.length})</div>
                        {reviewHistory.map((rd, i) => (
                          <div key={rd.id ?? i} className="mono-num" style={{ fontSize: "11px", color: "var(--text-secondary)" }}>
                            {formatReviewStatus(rd.decision)} — by {rd.reviewerName}
                            {rd.notes ? ` — "${rd.notes}"` : ""}
                            {rd.decidedAt ? ` (${rd.decidedAt})` : ""}
                          </div>
                        ))}
                      </div>
                    )}
                  </form>
                </div>

                {/* Right Column: Editable Extracted Fields & Line Items */}
                <form
                  onSubmit={handleSaveCorrections}
                  style={{
                    backgroundColor: "var(--bg-surface)",
                    border: "1px solid var(--border-hairline)",
                    borderRadius: "8px",
                    padding: "14px",
                    display: "grid",
                    gap: "12px",
                  }}
                >
                  <div style={{ fontWeight: 600, fontSize: "14px" }}>
                    Extracted Fields &amp; Line Items (Backend Re-Validated)
                  </div>

                  <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: "10px" }}>
                    <label style={{ display: "grid", gap: "4px", fontSize: "12px" }}>
                      Vendor Name
                      <input
                        type="text"
                        value={editForm.vendorName}
                        onChange={(e) => setEditForm({ ...editForm, vendorName: e.target.value })}
                        style={{ padding: "6px 8px", borderRadius: "6px", border: "1px solid var(--border-hairline)", fontSize: "13px" }}
                      />
                    </label>
                    <label style={{ display: "grid", gap: "4px", fontSize: "12px" }}>
                      Invoice Number
                      <input
                        type="text"
                        value={editForm.invoiceNumber}
                        onChange={(e) => setEditForm({ ...editForm, invoiceNumber: e.target.value })}
                        style={{ padding: "6px 8px", borderRadius: "6px", border: "1px solid var(--border-hairline)", fontSize: "13px" }}
                      />
                    </label>
                    <label style={{ display: "grid", gap: "4px", fontSize: "12px" }}>
                      Invoice Date
                      <input
                        type="date"
                        value={editForm.invoiceDate}
                        onChange={(e) => setEditForm({ ...editForm, invoiceDate: e.target.value })}
                        style={{ padding: "6px 8px", borderRadius: "6px", border: "1px solid var(--border-hairline)", fontSize: "13px" }}
                      />
                    </label>
                    <label style={{ display: "grid", gap: "4px", fontSize: "12px" }}>
                      Due Date
                      <input
                        type="date"
                        value={editForm.dueDate}
                        onChange={(e) => setEditForm({ ...editForm, dueDate: e.target.value })}
                        style={{ padding: "6px 8px", borderRadius: "6px", border: "1px solid var(--border-hairline)", fontSize: "13px" }}
                      />
                    </label>
                    <label style={{ display: "grid", gap: "4px", fontSize: "12px" }}>
                      Currency
                      <input
                        type="text"
                        value={editForm.currency}
                        onChange={(e) => setEditForm({ ...editForm, currency: e.target.value })}
                        placeholder="INR or USD"
                        style={{ padding: "6px 8px", borderRadius: "6px", border: "1px solid var(--border-hairline)", fontSize: "13px" }}
                      />
                    </label>
                    <label style={{ display: "grid", gap: "4px", fontSize: "12px" }}>
                      PO Number
                      <input
                        type="text"
                        value={editForm.poNumber}
                        onChange={(e) => setEditForm({ ...editForm, poNumber: e.target.value })}
                        style={{ padding: "6px 8px", borderRadius: "6px", border: "1px solid var(--border-hairline)", fontSize: "13px" }}
                      />
                    </label>
                    <label style={{ display: "grid", gap: "4px", fontSize: "12px" }}>
                      Subtotal
                      <input
                        type="text"
                        value={editForm.subtotal}
                        onChange={(e) => setEditForm({ ...editForm, subtotal: e.target.value })}
                        style={{ padding: "6px 8px", borderRadius: "6px", border: "1px solid var(--border-hairline)", fontSize: "13px" }}
                      />
                    </label>
                    <label style={{ display: "grid", gap: "4px", fontSize: "12px" }}>
                      Tax Amount
                      <input
                        type="text"
                        value={editForm.taxAmount}
                        onChange={(e) => setEditForm({ ...editForm, taxAmount: e.target.value })}
                        style={{ padding: "6px 8px", borderRadius: "6px", border: "1px solid var(--border-hairline)", fontSize: "13px" }}
                      />
                    </label>
                    <label style={{ display: "grid", gap: "4px", fontSize: "12px" }}>
                      Discount Amount
                      <input
                        type="text"
                        value={editForm.discountAmount}
                        onChange={(e) => setEditForm({ ...editForm, discountAmount: e.target.value })}
                        style={{ padding: "6px 8px", borderRadius: "6px", border: "1px solid var(--border-hairline)", fontSize: "13px" }}
                      />
                    </label>
                    <label style={{ display: "grid", gap: "4px", fontSize: "12px" }}>
                      Total Amount
                      <input
                        type="text"
                        value={editForm.totalAmount}
                        onChange={(e) => setEditForm({ ...editForm, totalAmount: e.target.value })}
                        style={{ padding: "6px 8px", borderRadius: "6px", border: "1px solid var(--border-hairline)", fontSize: "13px" }}
                      />
                    </label>
                  </div>

                  {/* Line Items Editor */}
                  <div style={{ display: "grid", gap: "8px" }}>
                    <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
                      <span style={{ fontSize: "12px", fontWeight: 600 }}>Line Items ({editForm.lineItems.length})</span>
                      <button
                        type="button"
                        onClick={() =>
                          setEditForm({
                            ...editForm,
                            lineItems: [
                              ...editForm.lineItems,
                              {
                                lineNumber: editForm.lineItems.length + 1,
                                description: "",
                                quantity: "",
                                unitPrice: "",
                                lineAmount: "",
                              },
                            ],
                          })
                        }
                        style={{
                          backgroundColor: "var(--bg-subtle)",
                          border: "1px solid var(--border-hairline)",
                          borderRadius: "6px",
                          padding: "4px 8px",
                          fontSize: "12px",
                          display: "inline-flex",
                          alignItems: "center",
                          gap: "4px",
                          cursor: "pointer",
                        }}
                      >
                        <Plus size={12} />
                        <span>Add Line</span>
                      </button>
                    </div>

                    <div style={{ maxHeight: "260px", overflowY: "auto", display: "grid", gap: "6px" }}>
                      {editForm.lineItems.map((li, idx) => (
                        <div
                          key={idx}
                          style={{
                            display: "grid",
                            gridTemplateColumns: "2fr 1fr 1fr 1fr auto",
                            gap: "6px",
                            alignItems: "center",
                          }}
                        >
                          <input
                            type="text"
                            value={li.description}
                            placeholder={`Line ${idx + 1} description`}
                            onChange={(e) => {
                              const next = [...editForm.lineItems];
                              next[idx] = { ...next[idx], description: e.target.value };
                              setEditForm({ ...editForm, lineItems: next });
                            }}
                            style={{ padding: "5px 7px", borderRadius: "5px", border: "1px solid var(--border-hairline)", fontSize: "12px" }}
                          />
                          <input
                            type="text"
                            value={li.quantity}
                            placeholder="Qty"
                            onChange={(e) => {
                              const next = [...editForm.lineItems];
                              next[idx] = { ...next[idx], quantity: e.target.value };
                              setEditForm({ ...editForm, lineItems: next });
                            }}
                            style={{ padding: "5px 7px", borderRadius: "5px", border: "1px solid var(--border-hairline)", fontSize: "12px" }}
                          />
                          <input
                            type="text"
                            value={li.unitPrice}
                            placeholder="Unit Price"
                            onChange={(e) => {
                              const next = [...editForm.lineItems];
                              next[idx] = { ...next[idx], unitPrice: e.target.value };
                              setEditForm({ ...editForm, lineItems: next });
                            }}
                            style={{ padding: "5px 7px", borderRadius: "5px", border: "1px solid var(--border-hairline)", fontSize: "12px" }}
                          />
                          <input
                            type="text"
                            value={li.lineAmount}
                            placeholder="Amount"
                            onChange={(e) => {
                              const next = [...editForm.lineItems];
                              next[idx] = { ...next[idx], lineAmount: e.target.value };
                              setEditForm({ ...editForm, lineItems: next });
                            }}
                            style={{ padding: "5px 7px", borderRadius: "5px", border: "1px solid var(--border-hairline)", fontSize: "12px" }}
                          />
                          <button
                            type="button"
                            aria-label={`Remove line ${idx + 1}`}
                            onClick={() => {
                              const next = editForm.lineItems.filter((_, i) => i !== idx);
                              setEditForm({ ...editForm, lineItems: next });
                            }}
                            style={{
                              backgroundColor: "transparent",
                              border: "1px solid var(--border-hairline)",
                              borderRadius: "5px",
                              padding: "5px",
                              cursor: "pointer",
                            }}
                          >
                            <Trash2 size={12} />
                          </button>
                        </div>
                      ))}
                    </div>
                  </div>

                  {editSaveMessage && (
                    <div style={{ fontSize: "12px", color: "var(--status-clear-fg)", fontWeight: 500 }}>{editSaveMessage}</div>
                  )}
                  {editSaveError && (
                    <div style={{ fontSize: "12px", color: "var(--status-failed-fg)", fontWeight: 500 }}>{editSaveError}</div>
                  )}

                  <button
                    type="submit"
                    disabled={savingEdits}
                    style={{
                      backgroundColor: "var(--accent-primary)",
                      color: "#FFFFFF",
                      border: "none",
                      borderRadius: "6px",
                      padding: "8px 14px",
                      fontSize: "13px",
                      fontWeight: 600,
                      display: "inline-flex",
                      alignItems: "center",
                      justifyContent: "center",
                      gap: "6px",
                      cursor: savingEdits ? "not-allowed" : "pointer",
                    }}
                  >
                    <Save size={14} />
                    <span>{savingEdits ? "Saving & Re-Validating..." : "Save & Re-Validate"}</span>
                  </button>
                </form>
              </div>
            )}
          </section>
        )}
      </main>
    </div>
  );
}