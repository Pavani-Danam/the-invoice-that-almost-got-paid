import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  AlertTriangle,
  ArrowRight,
  CheckCircle2,
  CopyCheck,
  FileSearch,
  FileSpreadsheet,
  FileText,
  FolderUp,
  Home,
  Loader2,
  Plus,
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

function getExtension(filename = "") {
  const idx = filename.lastIndexOf(".");
  if (idx < 0 || idx === filename.length - 1) return "";
  return filename.slice(idx + 1).toLowerCase();
}

function isFilledValue(val) {
  if (val === null || val === undefined) return false;
  const s = String(val).trim();
  return s !== "" && s !== "—" && s !== "-" && s.toLowerCase() !== "null" && s.toLowerCase() !== "n/a";
}

function formatMoney(amount, currency) {
  if (!isFilledValue(amount) || Number.isNaN(Number(amount))) {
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

function hasAllRequiredRowFields(inv) {
  const hasVendor = isFilledValue(inv?.vendorName);
  const hasInvoiceNum = isFilledValue(inv?.invoiceNumber);
  const hasInvoiceDate = isFilledValue(inv?.invoiceDate);
  const hasCurrency = isFilledValue(inv?.currency);
  const hasTotal = isFilledValue(inv?.totalAmount) && !Number.isNaN(Number(inv.totalAmount));
  return hasVendor && hasInvoiceNum && hasInvoiceDate && hasCurrency && hasTotal;
}

function formatOutcomeBadge(outcome, processingStatus, inv) {
  if (outcome === "INVALID_DOCUMENT" || processingStatus === "FAILED" || outcome === "FAILED") {
    return {
      variant: "INVALID",
      label: "Invalid document",
      bg: "var(--status-failed-bg)",
      fg: "var(--status-failed-fg)",
    };
  }
  if (hasAllRequiredRowFields(inv) && outcome !== "NEEDS_HUMAN_REVIEW") {
    return {
      variant: "CLEAR",
      label: "No issues detected",
      bg: "var(--status-clear-bg)",
      fg: "var(--status-clear-fg)",
    };
  }
  return {
    variant: "REVIEW",
    label: "Needs human review",
    bg: "var(--status-review-bg)",
    fg: "var(--status-review-fg)",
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
  const invoicesRef = useRef([]);

  const [invoices, setInvoices] = useState([]);
  const [loadingInvoices, setLoadingInvoices] = useState(true);
  const [backendError, setBackendError] = useState("");
  const [activeView, setActiveView] = useState("LANDING");

  const [searchQuery, setSearchQuery] = useState("");
  const [statusFilter, setStatusFilter] = useState("ALL");
  const [currencyFilter, setCurrencyFilter] = useState("ALL");
  const [vendorFilter, setVendorFilter] = useState("ALL");
  const [dateFilter, setDateFilter] = useState("");

  const [isDragging, setIsDragging] = useState(false);
  const [isUploading, setIsUploading] = useState(false);
  const [uploadError, setUploadError] = useState("");
  const [invalidDocWarning, setInvalidDocWarning] = useState("");
  const [duplicatePopup, setDuplicatePopup] = useState(null);
  const [selectedIds, setSelectedIds] = useState([]);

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

  useEffect(() => {
    invoicesRef.current = invoices;
  }, [invoices]);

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
            const invalidFiles = (batchData.files || []).filter(
              (f) => f.validationOutcome === "INVALID_DOCUMENT"
            );
            if (invalidFiles.length > 0) {
              setInvalidDocWarning(
                `Invalid document — this file is not an invoice: ${invalidFiles.map((f) => f.originalFilename).join(", ")}`
              );
            }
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
      setInvalidDocWarning("");
      setDuplicatePopup(null);

      if (rawFiles.length > MAX_BATCH_FILES) {
        setUploadError(
          `Selected ${rawFiles.length} files. Maximum supported per batch is ${MAX_BATCH_FILES} files.`
        );
        return;
      }

      const currentRows = invoicesRef.current || [];
      const existingFilenames = new Set(
        currentRows
          .map((row) => String(row?.originalFilename || "").trim().toLowerCase())
          .filter(Boolean)
      );
      const existingNameSizePairs = new Set(
        currentRows
          .map((row) => {
            const fname = String(row?.originalFilename || "").trim().toLowerCase();
            const fsize = row?.fileSizeBytes ?? row?.fileSize ?? null;
            return fname && fsize != null ? `${fname}::${fsize}` : null;
          })
          .filter(Boolean)
      );
      const seenInSelection = new Set();

      const validFiles = [];
      const clientRejections = [];
      const blockedDuplicates = [];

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

        const normName = String(f.name || "").trim().toLowerCase();
        const pairKey = `${normName}::${f.size}`;
        if (
          existingFilenames.has(normName) ||
          existingNameSizePairs.has(pairKey) ||
          seenInSelection.has(normName) ||
          seenInSelection.has(pairKey)
        ) {
          blockedDuplicates.push(f.name);
          continue;
        }

        seenInSelection.add(normName);
        seenInSelection.add(pairKey);
        validFiles.push(f);
      }

      if (blockedDuplicates.length > 0) {
        setDuplicatePopup({
          title: "Duplicate Invoice Not Accepted",
          files: blockedDuplicates,
          message:
            "This bill is already recorded in the database. No duplicate invoices are accepted.",
        });
      }

      if (validFiles.length === 0) {
        if (clientRejections.length > 0 && blockedDuplicates.length === 0) {
          setUploadError(`Skipped invalid file(s): ${clientRejections.slice(0, 3).join("; ")}`);
        }
        if (fileInputRef.current) {
          fileInputRef.current.value = "";
        }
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
        const backendDupes = [];

        for (let i = 0; i < validFiles.length; i += UPLOAD_CHUNK_SIZE) {
          const chunk = validFiles.slice(i, i + UPLOAD_CHUNK_SIZE);
          uploadedChunks += 1;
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

          for (const item of latestBatchStatus.files || []) {
            if (item.duplicateInBatch) {
              backendDupes.push(
                item.invoiceId
                  ? `${item.originalFilename} (matches Invoice #${item.invoiceId})`
                  : item.originalFilename
              );
            }
          }
          await fetchInvoices({ silent: true });
        }

        if (backendDupes.length > 0) {
          setDuplicatePopup({
            title: "Duplicate Invoice Not Accepted",
            files: backendDupes,
            message:
              "This bill is already recorded in the database. No duplicate invoices are accepted.",
          });
        }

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

  const handleDeleteInvoice = useCallback(
    async (inv) => {
      if (!inv || inv?.invoiceId == null) return;
      const label = inv.invoiceNumber || inv.originalFilename || inv.fileName || `#${inv?.invoiceId}`;
      const confirmed = window.confirm(`Delete invoice ${label} (ID ${inv?.invoiceId})? This cannot be undone.`);
      if (!confirmed) return;

      try {
        const res = await fetch(`${API_BASE}/api/invoices/${inv?.invoiceId}`, {
          method: "DELETE",
        });
        if (!res.ok) {
          let detail = "";
          try {
            const errJson = await res.json();
            detail = errJson?.error ? `: ${errJson.error}` : "";
          } catch (_) {}
          throw new Error(`Could not delete invoice (HTTP ${res.status})${detail}`);
        }
        if (selectedInvoice?.invoiceId === inv?.invoiceId) {
          setSelectedInvoice(null);
          setEditForm(null);
          setDetailError("");
        }
        setSelectedIds((prev) => prev.filter((id) => id !== inv?.invoiceId));
        await fetchInvoices({ silent: true });
      } catch (err) {
        setUploadError(err?.message || "Failed to delete invoice.");
      }
    },
    [fetchInvoices, selectedInvoice]
  );

  const toggleSelectInvoice = useCallback((invoiceId) => {
    setSelectedIds((prev) =>
      prev.includes(invoiceId) ? prev.filter((id) => id !== invoiceId) : [...prev, invoiceId]
    );
  }, []);

  const handlePaymentStatusChange = useCallback(async (row, nextStatus) => {
    const normalized = nextStatus === "PAID" ? "PAID" : "NOT_PAID";
    setInvoices((prev) =>
      prev.map((item) =>
        item?.invoiceId === row?.invoiceId ? { ...item, paymentStatus: normalized } : item
      )
    );
    try {
      const res = await fetch(`${API_BASE}/api/invoices/${row?.invoiceId}/payment-status`, {
        method: "PATCH",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ paymentStatus: normalized }),
      });
      if (!res.ok) {
        await fetch(`${API_BASE}/api/invoices/${row?.invoiceId}`, {
          method: "PUT",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ ...row, paymentStatus: normalized }),
        });
      }
    } catch (_) {}
  }, []);

  const handleInspectInvoice = useCallback(async (row) => {
    setEditSaveMessage("");
    setEditSaveError("");
    setReviewMessage("");
    setReviewError("");
    setDetailError("");
    setDetailLoading(true);
    try {
      const res = await fetch(`${API_BASE}/api/invoices/${row?.invoiceId}/extracted`);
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
    const saveTargetId = selectedInvoice?.invoiceId ?? selectedInvoice?.id;
    if (!saveTargetId || !editForm || savingEdits) return;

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

      const res = await fetch(`${API_BASE}/api/invoices/${saveTargetId}`, {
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
    const reviewTargetId = selectedInvoice?.invoiceId ?? selectedInvoice?.id;
    if (submittingReview) return;
    if (!reviewTargetId) {
      setReviewError("No valid invoice ID is loaded for review. Re-open Inspect and try again.");
      return;
    }

    setSubmittingReview(true);
    setReviewMessage("");
    setReviewError("");
    try {
      const res = await fetch(`${API_BASE}/api/invoices/${reviewTargetId}/review`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          decision: reviewDecisionChoice,
          reviewerName: reviewerName.trim(),
          notes: reviewNotes.trim(),
        }),
      });
      const rawText = await res.text();
      let body = null;
      try {
        body = rawText ? JSON.parse(rawText) : null;
      } catch (_) {
        body = null;
      }
      if (!res.ok) {
        throw new Error(body?.error || rawText || `Failed to record review decision (HTTP ${res.status})`);
      }

      if (body && typeof body === "object") {
        setSelectedInvoice(body);
        setEditForm(buildEditFormState(body));
      }
      setReviewMessage("Human review decision recorded.");
      setReviewNotes("");
      await fetchInvoices({ silent: true });
    } catch (err) {
      setReviewError(`${err?.message || "Could not record review decision."} Your inputs are preserved—retry.`);
    } finally {
      setSubmittingReview(false);
    }
  };

  const paidInvoices = useMemo(
    () => invoices.filter((inv) => inv.paymentStatus === "PAID"),
    [invoices]
  );
  const notPaidInvoices = useMemo(
    () => invoices.filter((inv) => inv.paymentStatus !== "PAID"),
    [invoices]
  );

  const handleBulkDeleteSelected = useCallback(async () => {
    if (selectedIds.length === 0) return;
    const targets = invoices.filter((row) => selectedIds.includes(row?.invoiceId));
    if (targets.length === 0) return;

    const previewLabels = targets
      .slice(0, 3)
      .map((row) => row.invoiceNumber || row.originalFilename || `#${row?.invoiceId}`)
      .join(", ");
    const extraCount = targets.length > 3 ? ` (+${targets.length - 3} more)` : "";
    const confirmed = window.confirm(
      `Delete ${targets.length} selected invoice(s): ${previewLabels}${extraCount}? This cannot be undone.`
    );
    if (!confirmed) return;

    const failedIds = [];
    const deletedIds = new Set();

    for (const inv of targets) {
      try {
        const res = await fetch(`${API_BASE}/api/invoices/${inv?.invoiceId}`, {
          method: "DELETE",
        });
        if (!res.ok) {
          failedIds.push(`#${inv?.invoiceId} (HTTP ${res.status})`);
        } else {
          deletedIds.add(inv?.invoiceId);
        }
      } catch (_) {
        failedIds.push(`#${inv?.invoiceId} (Network error)`);
      }
    }

    if (selectedInvoice && deletedIds.has(selectedInvoice?.invoiceId)) {
      setSelectedInvoice(null);
      setEditForm(null);
      setDetailError("");
    }

    setSelectedIds([]);
    await fetchInvoices({ silent: true });

    if (failedIds.length > 0) {
      setUploadError(`Some invoices could not be deleted: ${failedIds.join(", ")}`);
    } else {
      setUploadError("");
    }
  }, [selectedIds, invoices, selectedInvoice, fetchInvoices]);

  const summaryCounts = useMemo(() => {
    let total = invoices.length;
    let queuedOrProcessing = 0;
    let needsReview = 0;
    let noIssues = 0;
    let invalidDoc = 0;

    for (const inv of invoices) {
      const st = inv.processingStatus;
      const out = inv.validationOutcome;
      if (out === "INVALID_DOCUMENT" || st === "FAILED" || out === "FAILED") {
        invalidDoc += 1;
      } else if (["QUEUED", "PROCESSING", "TEXT_EXTRACTED", "FIELDS_EXTRACTED"].includes(st) || out === "PENDING") {
        queuedOrProcessing += 1;
      } else if (hasAllRequiredRowFields(inv) && out !== "NEEDS_HUMAN_REVIEW") {
        noIssues += 1;
      } else {
        needsReview += 1;
      }
    }

    return { total, queuedOrProcessing, needsReview, noIssues, invalidDoc };
  }, [invoices]);

  const vendorOptions = useMemo(() => {
    const names = new Set();
    for (const inv of invoices) {
      if (inv.vendorName && inv.vendorName.trim()) {
        names.add(inv.vendorName.trim());
      }
    }
    return Array.from(names).sort((a, b) => a.localeCompare(b));
  }, [invoices]);

  const filteredInvoices = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    return invoices.filter((inv) => {
      if (statusFilter !== "ALL") {
        const st = inv.processingStatus;
        const out = inv.validationOutcome;
        if (statusFilter === "QUEUED_PROCESSING") {
          const isActive =
            (["QUEUED", "PROCESSING", "TEXT_EXTRACTED", "FIELDS_EXTRACTED"].includes(st) || out === "PENDING") &&
            st !== "FAILED";
          if (!isActive) return false;
        } else if (statusFilter === "INVALID_DOCUMENT") {
          if (out !== "INVALID_DOCUMENT" && st !== "FAILED" && out !== "FAILED") return false;
        } else if (statusFilter === "NO_ISSUES_DETECTED") {
          if (out === "INVALID_DOCUMENT" || !(hasAllRequiredRowFields(inv) && out !== "NEEDS_HUMAN_REVIEW")) return false;
        } else if (statusFilter === "NEEDS_HUMAN_REVIEW") {
          const isActive =
            (["QUEUED", "PROCESSING", "TEXT_EXTRACTED", "FIELDS_EXTRACTED"].includes(st) || out === "PENDING") &&
            st !== "FAILED";
          if (isActive || out === "INVALID_DOCUMENT" || (hasAllRequiredRowFields(inv) && out !== "NEEDS_HUMAN_REVIEW")) return false;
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
          String(inv?.invoiceId ?? ""),
        ]
          .filter(Boolean)
          .join(" ")
          .toLowerCase();
        if (!hay.includes(q)) return false;
      }

      return true;
    });
  }, [invoices, searchQuery, statusFilter, currencyFilter, vendorFilter, dateFilter]);

  const visibleInvoiceIds = useMemo(
    () => filteredInvoices.map((inv) => inv?.invoiceId).filter((id) => id !== undefined && id !== null),
    [filteredInvoices]
  );
  const allVisibleSelected =
    visibleInvoiceIds.length > 0 && visibleInvoiceIds.every((id) => selectedIds.includes(id));

  const toggleSelectAllVisible = () => {
    if (allVisibleSelected) {
      const visibleSet = new Set(visibleInvoiceIds);
      setSelectedIds((prev) => prev.filter((id) => !visibleSet.has(id)));
    } else {
      setSelectedIds((prev) => Array.from(new Set([...prev, ...visibleInvoiceIds])));
    }
  };

  const resetFilters = () => {
    setSearchQuery("");
    setStatusFilter("ALL");
    setCurrencyFilter("ALL");
    setVendorFilter("ALL");
    setDateFilter("");
  };

  const missingList = Array.isArray(selectedInvoice?.missingFields) ? selectedInvoice.missingFields : [];
  const uncertainList = Array.isArray(selectedInvoice?.uncertainOrConflictingFields)
    ? selectedInvoice.uncertainOrConflictingFields
    : [];
  const issuesList = Array.isArray(selectedInvoice?.validationIssues) ? selectedInvoice.validationIssues : [];

  return (
    <div style={{ minHeight: "100vh", backgroundColor: "var(--bg-canvas)", color: "var(--text-primary)" }}>
      {duplicatePopup && (
        <div
          role="dialog"
          aria-modal="true"
          aria-label="Duplicate Invoice Warning"
          style={{
            position: "fixed",
            top: "24px",
            left: "50%",
            transform: "translateX(-50%)",
            zIndex: 999,
            width: "min(560px, calc(100vw - 32px))",
            backgroundColor: "#FFFBEB",
            color: "#78350F",
            border: "2px solid #F59E0B",
            borderRadius: "10px",
            padding: "16px 18px",
            boxShadow: "0 14px 36px rgba(0, 0, 0, 0.22)",
          }}
        >
          <div style={{ display: "flex", alignItems: "flex-start", justifyContent: "space-between", gap: "12px" }}>
            <div style={{ display: "flex", alignItems: "flex-start", gap: "10px" }}>
              <AlertTriangle size={22} color="#D97706" style={{ flexShrink: 0, marginTop: "1px" }} />
              <div>
                <div style={{ fontSize: "15px", fontWeight: 700, color: "#92400E" }}>
                  {duplicatePopup.title}
                </div>
                <div style={{ fontSize: "13px", marginTop: "4px", lineHeight: 1.45 }}>
                  {duplicatePopup.message}
                </div>
                {Array.isArray(duplicatePopup.files) && duplicatePopup.files.length > 0 && (
                  <div className="mono-num" style={{ fontSize: "12px", marginTop: "8px", fontWeight: 600 }}>
                    {duplicatePopup.files.join(", ")}
                  </div>
                )}
              </div>
            </div>
            <button
              type="button"
              aria-label="Close duplicate warning"
              onClick={() => setDuplicatePopup(null)}
              style={{
                backgroundColor: "#FFFFFF",
                color: "#92400E",
                border: "1px solid #F59E0B",
                borderRadius: "6px",
                padding: "4px 10px",
                fontSize: "12px",
                fontWeight: 700,
                cursor: "pointer",
                flexShrink: 0,
              }}
            >
              OK
            </button>
          </div>
        </div>
      )}

      {activeView === "LANDING" ? (
        <div>
          <header
            style={{
              backgroundColor: "var(--bg-surface)",
              borderBottom: "1px solid var(--border-hairline)",
              padding: "18px 24px",
            }}
          >
            <div
              style={{
                maxWidth: "1200px",
                margin: "0 auto",
                display: "flex",
                flexWrap: "wrap",
                alignItems: "center",
                justifyContent: "space-between",
                gap: "12px",
              }}
            >
              <div style={{ display: "flex", alignItems: "center", gap: "10px" }}>
                <span
                  style={{
                    width: "34px",
                    height: "34px",
                    borderRadius: "8px",
                    backgroundColor: "var(--accent-primary)",
                    color: "#FFFFFF",
                    display: "inline-flex",
                    alignItems: "center",
                    justifyContent: "center",
                  }}
                >
                  <FileSpreadsheet size={18} />
                </span>
                <div>
                  <div style={{ fontSize: "17px", fontWeight: 700, letterSpacing: "-0.01em" }}>SmartDocs</div>
                  <div style={{ fontSize: "12px", color: "var(--text-secondary)" }}>
                    City Council Accounts &amp; Invoice Verification
                  </div>
                </div>
              </div>

              <button
                type="button"
                onClick={() => setActiveView("DESK")}
                style={{
                  backgroundColor: "var(--accent-primary)",
                  color: "#FFFFFF",
                  border: "none",
                  borderRadius: "6px",
                  padding: "8px 16px",
                  fontSize: "13px",
                  fontWeight: 600,
                  display: "inline-flex",
                  alignItems: "center",
                  gap: "6px",
                  cursor: "pointer",
                }}
              >
                <span>Open Dashboard</span>
                <ArrowRight size={15} />
              </button>
            </div>
          </header>

          <main style={{ maxWidth: "1200px", margin: "0 auto", padding: "36px 24px 48px", display: "grid", gap: "24px" }}>
            <section
              style={{
                backgroundColor: "var(--bg-surface)",
                border: "1px solid var(--border-hairline)",
                borderRadius: "10px",
                padding: "32px",
                display: "grid",
                gridTemplateColumns: "repeat(auto-fit, minmax(300px, 1fr))",
                gap: "28px",
                alignItems: "center",
              }}
            >
              <div>
                <div
                  style={{
                    display: "inline-flex",
                    alignItems: "center",
                    gap: "6px",
                    backgroundColor: "var(--bg-subtle)",
                    border: "1px solid var(--border-hairline)",
                    borderRadius: "999px",
                    padding: "4px 12px",
                    fontSize: "12px",
                    fontWeight: 600,
                    color: "var(--accent-primary)",
                  }}
                >
                  <span>SmartDocs Accounts Workspace</span>
                </div>

                <h1 style={{ margin: "14px 0 10px", fontSize: "30px", lineHeight: 1.2, fontWeight: 700, letterSpacing: "-0.02em" }}>
                  Process and verify invoices with structured checks for council accounts teams.
                </h1>

                <p style={{ margin: "0 0 22px", fontSize: "14px", color: "var(--text-secondary)", maxWidth: "560px" }}>
                  Upload PDF and image invoices, extract key billing details, flag incomplete or mismatched entries for review, and prevent duplicate submissions before payment tracking.
                </p>

                <button
                  type="button"
                  onClick={() => setActiveView("DESK")}
                  style={{
                    backgroundColor: "var(--accent-primary)",
                    color: "#FFFFFF",
                    border: "none",
                    borderRadius: "7px",
                    padding: "11px 20px",
                    fontSize: "14px",
                    fontWeight: 600,
                    display: "inline-flex",
                    alignItems: "center",
                    gap: "8px",
                    cursor: "pointer",
                  }}
                >
                  <span>Open Dashboard</span>
                  <ArrowRight size={16} />
                </button>
              </div>

              <div
                style={{
                  backgroundColor: "var(--bg-subtle)",
                  border: "1px solid var(--border-hairline)",
                  borderRadius: "8px",
                  padding: "20px",
                  display: "grid",
                  gap: "12px",
                }}
              >
                <div style={{ fontSize: "12px", fontWeight: 700, color: "var(--text-secondary)", textTransform: "uppercase", letterSpacing: "0.04em" }}>
                  Verification Workflow
                </div>

                <div
                  style={{
                    backgroundColor: "var(--bg-surface)",
                    border: "1px solid var(--border-hairline)",
                    borderRadius: "7px",
                    padding: "12px 14px",
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    gap: "10px",
                  }}
                >
                  <span style={{ fontSize: "13px", fontWeight: 600 }}>1. Invoice Extraction</span>
                  <span style={{ fontSize: "12px", color: "var(--text-secondary)" }}>PDF &amp; Image OCR</span>
                </div>

                <div
                  style={{
                    backgroundColor: "var(--bg-surface)",
                    border: "1px solid var(--border-hairline)",
                    borderRadius: "7px",
                    padding: "12px 14px",
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    gap: "10px",
                  }}
                >
                  <span style={{ fontSize: "13px", fontWeight: 600 }}>2. Field &amp; Audit Verification</span>
                  <span className="smartdocs-outcome-badge" style={{ backgroundColor: "var(--status-clear-bg)", color: "var(--status-clear-fg)" }}>
                    Clear / Review
                  </span>
                </div>

                <div
                  style={{
                    backgroundColor: "var(--bg-surface)",
                    border: "1px solid var(--border-hairline)",
                    borderRadius: "7px",
                    padding: "12px 14px",
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    gap: "10px",
                  }}
                >
                  <span style={{ fontSize: "13px", fontWeight: 600 }}>3. Duplicate Prevention</span>
                  <span className="smartdocs-outcome-badge" style={{ backgroundColor: "var(--status-review-bg)", color: "var(--status-review-fg)" }}>
                    Blocked
                  </span>
                </div>
              </div>
            </section>

            <section
              aria-label="Core Capabilities"
              style={{
                display: "grid",
                gridTemplateColumns: "repeat(auto-fit, minmax(260px, 1fr))",
                gap: "16px",
              }}
            >
              <div
                style={{
                  backgroundColor: "var(--bg-surface)",
                  border: "1px solid var(--border-hairline)",
                  borderRadius: "8px",
                  padding: "20px",
                }}
              >
                <div style={{ display: "inline-flex", alignItems: "center", gap: "8px", fontWeight: 600, fontSize: "15px" }}>
                  <FileSpreadsheet size={18} color="#1E3A5F" />
                  <span>Invoice Extraction</span>
                </div>
                <p style={{ margin: "8px 0 0", fontSize: "13px", color: "var(--text-secondary)" }}>
                  Extracts vendor details, invoice numbers, dates, currencies, totals, and line items from uploaded PDF and image files.
                </p>
              </div>

              <div
                style={{
                  backgroundColor: "var(--bg-surface)",
                  border: "1px solid var(--border-hairline)",
                  borderRadius: "8px",
                  padding: "20px",
                }}
              >
                <div style={{ display: "inline-flex", alignItems: "center", gap: "8px", fontWeight: 600, fontSize: "15px" }}>
                  <FileSearch size={18} color="#1E3A5F" />
                  <span>Invoice Verification</span>
                </div>
                <p style={{ margin: "8px 0 0", fontSize: "13px", color: "var(--text-secondary)" }}>
                  Checks required fields, totals, and dates, highlighting items that need human review and flagging non-invoice documents.
                </p>
              </div>

              <div
                style={{
                  backgroundColor: "var(--bg-surface)",
                  border: "1px solid var(--border-hairline)",
                  borderRadius: "8px",
                  padding: "20px",
                }}
              >
                <div style={{ display: "inline-flex", alignItems: "center", gap: "8px", fontWeight: 600, fontSize: "15px" }}>
                  <CopyCheck size={18} color="#1E3A5F" />
                  <span>Duplicate Detection</span>
                </div>
                <p style={{ margin: "8px 0 0", fontSize: "13px", color: "var(--text-secondary)" }}>
                  Prevents duplicate bills already stored in the ledger from entering the database and alerts reviewers with a warning popup.
                </p>
              </div>
            </section>
          </main>
        </div>
      ) : (
        <>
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
                gap: "16px",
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

              <div style={{ display: "flex", flexWrap: "wrap", alignItems: "center", gap: "10px" }}>
                <button
                  type="button"
                  onClick={() => setActiveView("LANDING")}
                  style={{
                    backgroundColor: "var(--bg-surface)",
                    color: "var(--text-primary)",
                    border: "1px solid var(--border-hairline)",
                    borderRadius: "8px",
                    padding: "6px 12px",
                    fontSize: "12px",
                    fontWeight: 600,
                    display: "inline-flex",
                    alignItems: "center",
                    gap: "6px",
                    cursor: "pointer",
                  }}
                >
                  <Home size={14} />
                  <span>Landing Page</span>
                </button>

                <div
                  role="tablist"
                  aria-label="Workspace Sections"
                  style={{
                    display: "inline-flex",
                    backgroundColor: "var(--bg-subtle)",
                    border: "1px solid var(--border-hairline)",
                    borderRadius: "8px",
                    padding: "3px",
                    gap: "4px",
                  }}
                >
                  <button
                    type="button"
                    role="tab"
                    aria-selected={activeView === "DESK"}
                    onClick={() => setActiveView("DESK")}
                    style={{
                      backgroundColor: activeView === "DESK" ? "var(--accent-primary)" : "transparent",
                      color: activeView === "DESK" ? "#FFFFFF" : "var(--text-primary)",
                      border: "none",
                      borderRadius: "6px",
                      padding: "6px 12px",
                      fontSize: "12px",
                      fontWeight: 600,
                      cursor: "pointer",
                    }}
                  >
                    Verification Desk
                  </button>
                  <button
                    type="button"
                    role="tab"
                    aria-selected={activeView === "PAYMENTS"}
                    onClick={() => setActiveView("PAYMENTS")}
                    style={{
                      backgroundColor: activeView === "PAYMENTS" ? "var(--accent-primary)" : "transparent",
                      color: activeView === "PAYMENTS" ? "#FFFFFF" : "var(--text-primary)",
                      border: "none",
                      borderRadius: "6px",
                      padding: "6px 12px",
                      fontSize: "12px",
                      fontWeight: 600,
                      cursor: "pointer",
                    }}
                  >
                    Paid &amp; Not Paid Lists ({paidInvoices.length} / {notPaidInvoices.length})
                  </button>
                </div>
              </div>
            </div>
          </header>

          <main style={{ maxWidth: "1360px", margin: "0 auto", padding: "24px", display: "grid", gap: "20px" }}>
            {invalidDocWarning && (
              <div
                role="alert"
                style={{
                  backgroundColor: "var(--status-failed-bg)",
                  color: "var(--status-failed-fg)",
                  border: "1px solid #EF4444",
                  borderRadius: "8px",
                  padding: "12px 16px",
                  display: "flex",
                  alignItems: "center",
                  justifyContent: "space-between",
                  gap: "12px",
                  fontWeight: 600,
                  fontSize: "13px",
                }}
              >
                <div style={{ display: "flex", alignItems: "center", gap: "8px" }}>
                  <ShieldAlert size={18} />
                  <span>{invalidDocWarning}</span>
                </div>
                <button
                  type="button"
                  onClick={() => setInvalidDocWarning("")}
                  style={{
                    backgroundColor: "#FFFFFF",
                    color: "var(--status-failed-fg)",
                    border: "1px solid #FCA5A5",
                    borderRadius: "6px",
                    padding: "4px 10px",
                    fontSize: "12px",
                    fontWeight: 600,
                    cursor: "pointer",
                  }}
                >
                  Dismiss
                </button>
              </div>
            )}

            {backendError && (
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
                { key: "INVALID_DOCUMENT", label: "Invalid Document", value: summaryCounts.invalidDoc },
              ].map((card) => {
                const active = activeView === "DESK" && statusFilter === card.key;
                return (
                  <button
                    key={card.key}
                    type="button"
                    onClick={() => {
                      setActiveView("DESK");
                      setStatusFilter(card.key);
                    }}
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

            {activeView === "PAYMENTS" ? (
              <section
                aria-label="Paid and Not Paid Invoices"
                style={{
                  display: "grid",
                  gridTemplateColumns: "repeat(auto-fit, minmax(380px, 1fr))",
                  gap: "20px",
                  alignItems: "start",
                }}
              >
                <div
                  style={{
                    backgroundColor: "var(--bg-surface)",
                    border: "1px solid var(--border-hairline)",
                    borderRadius: "8px",
                    padding: "18px",
                  }}
                >
                  <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: "12px" }}>
                    <h2 style={{ margin: 0, fontSize: "16px", fontWeight: 600 }}>Not Paid Invoices</h2>
                    <span className="mono-num" style={{ fontSize: "12px", fontWeight: 600, color: "var(--text-secondary)" }}>
                      {notPaidInvoices.length} item(s)
                    </span>
                  </div>
                  {notPaidInvoices.length === 0 ? (
                    <div style={{ padding: "20px", fontSize: "13px", color: "var(--text-secondary)" }}>
                      No unpaid invoices right now.
                    </div>
                  ) : (
                    <div style={{ display: "grid", gap: "8px" }}>
                      {notPaidInvoices.map((inv) => (
                        <div
                          key={inv?.invoiceId}
                          style={{
                            display: "flex",
                            alignItems: "center",
                            justifyContent: "space-between",
                            gap: "12px",
                            padding: "10px 12px",
                            borderRadius: "6px",
                            border: "1px solid var(--border-hairline)",
                            backgroundColor: "var(--bg-subtle)",
                          }}
                        >
                          <div style={{ minWidth: 0 }}>
                            <div style={{ fontSize: "13px", fontWeight: 600, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
                              #{inv?.invoiceId} · {inv.vendorName || inv.originalFilename}
                            </div>
                            <div className="mono-num" style={{ fontSize: "11px", color: "var(--text-secondary)" }}>
                              {inv.invoiceNumber || "—"} · {inv.originalFilename}
                            </div>
                          </div>
                          <div style={{ display: "flex", alignItems: "center", gap: "10px", flexShrink: 0 }}>
                            <span className="mono-num" style={{ fontSize: "13px", fontWeight: 600 }}>
                              {formatMoney(inv.totalAmount, inv.currency)}
                            </span>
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
                              }}
                            >
                              Inspect
                            </button>
                          </div>
                        </div>
                      ))}
                    </div>
                  )}
                </div>

                <div
                  style={{
                    backgroundColor: "var(--bg-surface)",
                    border: "1px solid var(--border-hairline)",
                    borderRadius: "8px",
                    padding: "18px",
                  }}
                >
                  <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: "12px" }}>
                    <h2 style={{ margin: 0, fontSize: "16px", fontWeight: 600 }}>Paid Invoices</h2>
                    <span className="mono-num" style={{ fontSize: "12px", fontWeight: 600, color: "var(--text-secondary)" }}>
                      {paidInvoices.length} item(s)
                    </span>
                  </div>
                  {paidInvoices.length === 0 ? (
                    <div style={{ padding: "20px", fontSize: "13px", color: "var(--text-secondary)" }}>
                      No invoices marked as Paid yet.
                    </div>
                  ) : (
                    <div style={{ display: "grid", gap: "8px" }}>
                      {paidInvoices.map((inv) => (
                        <div
                          key={inv?.invoiceId}
                          style={{
                            display: "flex",
                            alignItems: "center",
                            justifyContent: "space-between",
                            gap: "12px",
                            padding: "10px 12px",
                            borderRadius: "6px",
                            border: "1px solid var(--border-hairline)",
                            backgroundColor: "var(--bg-subtle)",
                          }}
                        >
                          <div style={{ minWidth: 0 }}>
                            <div style={{ fontSize: "13px", fontWeight: 600, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
                              #{inv?.invoiceId} · {inv.vendorName || inv.originalFilename}
                            </div>
                            <div className="mono-num" style={{ fontSize: "11px", color: "var(--text-secondary)" }}>
                              {inv.invoiceNumber || "—"} · {inv.originalFilename}
                            </div>
                          </div>
                          <div style={{ display: "flex", alignItems: "center", gap: "10px", flexShrink: 0 }}>
                            <span className="mono-num" style={{ fontSize: "13px", fontWeight: 600 }}>
                              {formatMoney(inv.totalAmount, inv.currency)}
                            </span>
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
                              }}
                            >
                              Inspect
                            </button>
                          </div>
                        </div>
                      ))}
                    </div>
                  )}
                </div>
              </section>
            ) : (
              <>
                <section
                  aria-label="Invoice Upload"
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
                    <span>Invoice Upload</span>
                  </div>

                  <p style={{ margin: "6px auto 14px", maxWidth: "680px", fontSize: "13px", color: "var(--text-secondary)" }}>
                    Drag &amp; drop or select PDF, PNG, JPG, or JPEG files (max 10 MB each) for verification and human review.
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

                  {uploadError && (
                    <div style={{ marginTop: "10px", fontSize: "13px", color: "var(--status-failed-fg)", fontWeight: 500 }}>
                      {uploadError}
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
                        Showing {filteredInvoices.length} of {invoices.length} invoices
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
                        <option value="NO_ISSUES_DETECTED">No Issues Detected</option>
                        <option value="NEEDS_HUMAN_REVIEW">Needs Human Review</option>
                        <option value="INVALID_DOCUMENT">Invalid Document</option>
                        <option value="QUEUED_PROCESSING">Queued / Processing</option>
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
                      {selectedIds.length > 0 && (
                        <div style={{ display: "inline-flex", alignItems: "center", gap: "6px" }}>
                          <button
                            type="button"
                            onClick={handleBulkDeleteSelected}
                            style={{
                              padding: "7px 12px",
                              borderRadius: "6px",
                              border: "1px solid #DC2626",
                              backgroundColor: "#DC2626",
                              color: "#FFFFFF",
                              fontSize: "12px",
                              fontWeight: 600,
                              cursor: "pointer",
                            }}
                          >
                            Delete Selected ({selectedIds.length})
                          </button>
                          <button
                            type="button"
                            onClick={() => setSelectedIds([])}
                            style={{
                              padding: "7px 10px",
                              borderRadius: "6px",
                              border: "1px solid var(--border-hairline)",
                              backgroundColor: "var(--bg-surface)",
                              color: "var(--text-primary)",
                              fontSize: "12px",
                              fontWeight: 500,
                              cursor: "pointer",
                            }}
                          >
                            Clear Selection
                          </button>
                        </div>
                      )}
                    </div>
                  </div>

                  {loadingInvoices ? (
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
                      <table className="smartdocs-ledger-table" style={{ fontSize: "13px" }}>
                        <thead>
                          <tr style={{ backgroundColor: "var(--bg-subtle)", textAlign: "left", borderBottom: "1px solid var(--border-hairline)" }}>
                            <th style={{ padding: "10px 10px", width: "36px" }}>
                              <input
                                type="checkbox"
                                aria-label="Select all visible invoices"
                                checked={allVisibleSelected}
                                onChange={toggleSelectAllVisible}
                                style={{ cursor: "pointer" }}
                              />
                            </th>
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
                            const badge = formatOutcomeBadge(inv.validationOutcome, inv.processingStatus, inv);
                            const isClear = badge.variant === "CLEAR";
                            const isInvalid = badge.variant === "INVALID";
                            return (
                              <tr key={inv?.invoiceId} style={{ borderBottom: "1px solid var(--border-hairline)" }}>
                                <td style={{ padding: "10px 10px", width: "36px" }}>
                                  <input
                                    type="checkbox"
                                    aria-label={"Select invoice #" + inv?.invoiceId}
                                    checked={selectedIds.includes(inv?.invoiceId)}
                                    onChange={() => toggleSelectInvoice(inv?.invoiceId)}
                                    style={{ cursor: "pointer" }}
                                  />
                                </td>
                                <td style={{ padding: "10px 12px", whiteSpace: "nowrap" }}>
                                  <span
                                    className="smartdocs-outcome-badge"
                                    style={{
                                      backgroundColor: badge.bg,
                                      color: badge.fg,
                                    }}
                                  >
                                    {isClear ? (
                                      <CheckCircle2 size={13} />
                                    ) : isInvalid ? (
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
                                    #{inv?.invoiceId} · {inv.originalFilename}
                                  </div>
                                </td>
                                <td className="mono-num" style={{ padding: "10px 12px" }}>
                                  {isFilledValue(inv.invoiceNumber) ? inv.invoiceNumber : "—"}
                                </td>
                                <td className="mono-num" style={{ padding: "10px 12px" }}>
                                  {isFilledValue(inv.invoiceDate) ? inv.invoiceDate : "—"}
                                </td>
                                <td className="mono-num" style={{ padding: "10px 12px" }}>
                                  {isFilledValue(inv.currency) ? inv.currency : "—"}
                                </td>
                                <td className="mono-num" style={{ padding: "10px 12px", textAlign: "right", fontWeight: 600 }}>
                                  {formatMoney(inv.totalAmount, inv.currency)}
                                </td>
                                <td style={{ padding: "10px 12px" }}>{formatReviewStatus(inv.reviewStatus)}</td>
                                <td style={{ padding: "10px 12px", whiteSpace: "nowrap" }}>
                                  <select
                                    aria-label={`Payment status for invoice ${inv?.invoiceId}`}
                                    className="smartdocs-payment-select"
                                    value={inv.paymentStatus === "PAID" ? "PAID" : "NOT_PAID"}
                                    onChange={(e) => handlePaymentStatusChange(inv, e.target.value)}
                                  >
                                    <option value="NOT_PAID">Not Paid</option>
                                    <option value="PAID">Paid</option>
                                  </select>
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
                                    }}
                                  >
                                    Inspect
                                  </button>
                                  <button
                                    type="button"
                                    onClick={() => handleDeleteInvoice(inv)}
                                    style={{
                                      marginLeft: "6px",
                                      padding: "4px 10px",
                                      borderRadius: "6px",
                                      border: "1px solid #dc2626",
                                      backgroundColor: "transparent",
                                      color: "#dc2626",
                                      fontSize: "12px",
                                      fontWeight: 600,
                                      cursor: "pointer",
                                    }}
                                  >
                                    Delete
                                  </button>
                                </td>
                              </tr>
                            );
                          })}
                        </tbody>
                      </table>
                    </div>
                  )}
                </section>
              </>
            )}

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
                        ? `Invoice #${selectedInvoice?.invoiceId ?? selectedInvoice?.id ?? "—"} — ${selectedInvoice.originalFilename || "Verification Dossier"}`
                        : "Invoice Verification Dossier"}
                    </h3>
                    <div style={{ display: "flex", flexWrap: "wrap", gap: "14px", fontSize: "12px", color: "var(--text-secondary)", marginTop: "4px" }}>
                      <span>Processing Status: <strong>{selectedInvoice?.processingStatus || "—"}</strong></span>
                      <span>Validation Outcome: <strong>{selectedInvoice?.validationOutcomeLabel || selectedInvoice?.validationOutcome || "—"}</strong></span>
                      <span>Human Review Status: <strong>{formatReviewStatus(selectedInvoice?.reviewStatus)}</strong></span>
                      <span>Payment Status: <strong>{selectedInvoice?.paymentStatus === "PAID" ? "Paid" : "Not Paid"}</strong></span>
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
                    <div style={{ display: "grid", gap: "16px" }}>
                      <div style={{ backgroundColor: "var(--bg-subtle)", border: "1px solid var(--border-hairline)", borderRadius: "8px", padding: "14px" }}>
                        <div style={{ fontWeight: 600, fontSize: "14px", marginBottom: "8px" }}>
                          Validation Findings &amp; Warnings ({issuesList.length})
                        </div>

                        {selectedInvoice?.errorMessage && (
                          <div style={{ marginBottom: "8px", fontSize: "12px", color: "var(--status-failed-fg)", fontWeight: 600 }}>
                            {selectedInvoice.errorMessage}
                          </div>
                        )}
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
                            No validation issues recorded.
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
                      </form>
                    </div>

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
        </>
      )}
    </div>
  );
}