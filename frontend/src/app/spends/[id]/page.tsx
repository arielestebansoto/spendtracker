"use client";

import { useEffect, useState, useCallback, useRef } from "react";
import Link from "next/link";
import { useRouter, useParams, useSearchParams } from "next/navigation";
import { useAuth } from "@/app/components/AuthProvider";
import { apiFetch } from "@/app/lib/api";
import LoadingState from "@/app/components/LoadingState";
import ErrorState from "@/app/components/ErrorState";
import Toast from "@/app/components/Toast";
import NewSpendButton from "@/app/components/NewSpendButton";
import DeleteSpendModal from "@/app/components/DeleteSpendModal";
import SpendStatusBadge from "@/app/components/SpendStatusBadge";
import { SpendStatus, isInProgress, usePollWhile } from "@/app/lib/spendStatus";
import { retrySpend } from "@/app/lib/retrySpend";

type SpendDetail = {
  id: string;
  categoryId: string;
  category: string;
  description: string;
  amount: number;
  spendDate: string;
  receiptUrl: string | null;
  status: SpendStatus;
  // Set only on a FAILED Spend that cannot be retried.
  failureReason: "UNREADABLE_RECEIPT" | null;
  // A PROCESSED Spend read from its receipt; false for one the user completed by hand.
  reclassifiable: boolean;
};

// The way out of a failed receipt, spelled out in the error box: users don't find the Edit button on their own.
function EditToComplete({ spendId }: { spendId: string }) {
  return (
    <p className="mt-3 text-sm text-foreground">
      <Link href={`/spends/${spendId}/edit`} className="font-semibold underline underline-offset-4">
        Edit this spend
      </Link>{" "}
      to enter the amount, date and category yourself.
    </p>
  );
}

function formatCurrency(amount: number) {
  return `$${amount.toLocaleString()}`;
}

function formatDate(dateStr: string) {
  const date = new Date(dateStr + "T00:00:00");
  return date.toLocaleDateString("en-US", {
    month: "long",
    day: "numeric",
    year: "numeric",
  });
}

export default function ViewSpendPage() {
  const { user, isLoading: authLoading } = useAuth();
  const router = useRouter();
  const params = useParams();
  const spendId = params.id as string;
  const searchParams = useSearchParams();

  // The new spend page adds ?created=receipt|manual so this page can confirm the create.
  const [createdMessage, setCreatedMessage] = useState<string | null>(() => {
    const created = searchParams.get("created");
    if (created === "receipt") return "Receipt uploaded. We are reading it now.";
    if (created === "manual") return "Spend created.";
    return null;
  });
  // Stable, so the polling re-renders do not restart the toast timer.
  const dismissCreatedToast = useCallback(() => setCreatedMessage(null), []);

  // Drop the flag so a reload does not show the toast again.
  useEffect(() => {
    if (searchParams.has("created")) router.replace(`/spends/${spendId}`);
  }, [searchParams, router, spendId]);

  const [spend, setSpend] = useState<SpendDetail | null>(null);
  const [isLoading, setIsLoading] = useState(true);
  const [error, setError] = useState(false);
  const [receiptDataUrl, setReceiptDataUrl] = useState<string | null>(null);
  const [receiptContentType, setReceiptContentType] = useState<string | null>(null);

  const fetchReceipt = useCallback(async (url: string) => {
    try {
      const response = await apiFetch(url);
      if (!response.ok) throw new Error("Failed to load receipt");
      setReceiptContentType(response.headers.get("content-type"));
      const blob = await response.blob();
      const dataUrl = await new Promise<string>((resolve, reject) => {
        const reader = new FileReader();
        reader.onloadend = () => resolve(reader.result as string);
        reader.onerror = reject;
        reader.readAsDataURL(blob);
      });
      setReceiptDataUrl(dataUrl);
    } catch {
      setReceiptDataUrl(null);
    }
  }, []);

  // Each poll bumps this counter, which re-runs the fetch below.
  const [pollCount, setPollCount] = useState(0);
  const receiptRequestedRef = useRef(false);
  // "Try again" on the error state bumps this counter to fetch the Spend again.
  const [retryCount, setRetryCount] = useState(0);

  useEffect(() => {
    async function load() {
      try {
        const response = await apiFetch(`/api/v1/spends/${spendId}`);
        if (!response.ok) throw new Error("Not found");
        const data: SpendDetail = await response.json();
        setSpend(data);
        // The receipt URL does not change between polls, so the image is fetched only once.
        if (data.receiptUrl && !receiptRequestedRef.current) {
          receiptRequestedRef.current = true;
          fetchReceipt(data.receiptUrl);
        }
      } catch {
        // A failed background refresh keeps the current data; the next poll tries again.
        if (pollCount === 0) setError(true);
      } finally {
        setIsLoading(false);
      }
    }
    if (user) load();
  }, [user, spendId, fetchReceipt, pollCount, retryCount]);

  // Reclassify only recalculates the Category. The Spend comes back in progress, which locks it
  // and starts the polling below until it is PROCESSED again.
  const [isReclassifying, setIsReclassifying] = useState(false);
  const [reclassifyError, setReclassifyError] = useState(false);

  async function reclassify() {
    setIsReclassifying(true);
    setReclassifyError(false);
    try {
      const response = await apiFetch(`/api/v1/spends/${spendId}/reclassify`, { method: "POST" });
      if (!response.ok) throw new Error("Reclassify failed");
      const data: SpendDetail = await response.json();
      setSpend(data);
    } catch {
      setReclassifyError(true);
    } finally {
      setIsReclassifying(false);
    }
  }

  // Poll only while the Spend is still being processed.
  usePollWhile(spend !== null && isInProgress(spend.status), () =>
    setPollCount((count) => count + 1)
  );

  const [retryFailed, setRetryFailed] = useState(false);

  async function handleRetry() {
    setRetryFailed(false);
    if (await retrySpend(spendId)) {
      // Back to PENDING on screen right away; this also restarts the polling.
      setSpend((current) => (current ? { ...current, status: "PENDING" } : current));
    } else {
      setRetryFailed(true);
    }
  }

  const [isDeleteOpen, setIsDeleteOpen] = useState(false);
  const [isDeleting, setIsDeleting] = useState(false);
  const [deleteFailed, setDeleteFailed] = useState(false);
  const dismissDeleteFailedToast = useCallback(() => setDeleteFailed(false), []);

  // Back to the spends page, which confirms the delete (?deleted=1).
  async function handleDelete() {
    setIsDeleting(true);
    try {
      const response = await apiFetch(`/api/v1/spends/${spendId}`, { method: "DELETE" });
      if (!response.ok) throw new Error("Failed to delete");
      router.push("/spends?deleted=1");
    } catch {
      setIsDeleting(false);
      setIsDeleteOpen(false);
      setDeleteFailed(true);
    }
  }

  if (authLoading || !user) return <LoadingState />;
  if (error) {
    return (
      <ErrorState
        message="Could not load spend."
        onRetry={() => {
          setError(false);
          setIsLoading(true);
          setRetryCount((count) => count + 1);
        }}
      />
    );
  }
  if (isLoading || !spend) return <LoadingState />;

  return (
    <div className="max-w-2xl mx-auto px-4 pt-8 pb-24">
      {createdMessage && <Toast message={createdMessage} onDismiss={dismissCreatedToast} />}

      {deleteFailed && (
        <Toast
          message="Could not delete spend. Try again."
          variant="error"
          onDismiss={dismissDeleteFailedToast}
        />
      )}

      {isDeleteOpen && (
        <DeleteSpendModal
          onConfirm={handleDelete}
          onCancel={() => setIsDeleteOpen(false)}
          isDeleting={isDeleting}
        />
      )}

      <Link
        href="/spends"
        className="inline-block mb-3 text-sm text-muted-foreground hover:text-foreground transition"
      >
        ← Spends
      </Link>

      <div className="flex items-center gap-3 mb-3">
        <h1 className="text-2xl font-bold">Spend detail</h1>
        <SpendStatusBadge status={spend.status} />
      </div>

      <div className="flex flex-wrap gap-2 mb-6">
        <button
          onClick={() => router.push(`/spends/${spendId}/edit`)}
          disabled={isInProgress(spend.status)}
          className="px-4 py-2 rounded-lg border border-border text-sm hover:bg-accent transition disabled:opacity-50 disabled:cursor-not-allowed"
        >
          Edit
        </button>
        {spend.receiptUrl && (
          <button
            onClick={reclassify}
            disabled={isReclassifying || !spend.reclassifiable}
            className="px-4 py-2 rounded-lg border border-border text-sm hover:bg-accent transition disabled:opacity-50 disabled:cursor-not-allowed"
          >
            Reclassify
          </button>
        )}
        {spend.status === "FAILED" && spend.failureReason !== "UNREADABLE_RECEIPT" && (
          <button
            onClick={handleRetry}
            className="px-4 py-2 rounded-lg border border-border text-sm hover:bg-accent transition"
          >
            Retry
          </button>
        )}
        <button
          onClick={() => setIsDeleteOpen(true)}
          className="px-4 py-2 rounded-lg border border-border text-sm text-destructive hover:bg-destructive hover:text-destructive-foreground transition"
        >
          Delete
        </button>
      </div>

      {reclassifyError && (
        <p className="mb-4 text-sm text-destructive">
          Could not reclassify this spend. Please try again.
        </p>
      )}

      {isInProgress(spend.status) && (
        <div className="rounded-xl border border-border p-6">
          <p className="text-sm font-medium">We are reading your receipt</p>
          <p className="mt-1 text-sm text-muted-foreground">
            The amount, date, description and category will appear here when it is done. This page
            updates by itself.
          </p>
        </div>
      )}

      {spend.status === "FAILED" && spend.failureReason === "UNREADABLE_RECEIPT" && (
        <div className="rounded-xl border border-destructive/50 bg-destructive/10 p-6">
          <p className="text-sm font-medium text-destructive">We could not read this receipt</p>
          <p className="mt-1 text-sm text-muted-foreground">
            No text was found in the file, or it has more than one page. Your photo is saved.
          </p>
          <EditToComplete spendId={spendId} />
          <p className="mt-1 text-sm text-muted-foreground">
            Or delete it and upload a clearer photo.
          </p>
        </div>
      )}

      {spend.status === "FAILED" && spend.failureReason !== "UNREADABLE_RECEIPT" && (
        <div className="rounded-xl border border-destructive/50 bg-destructive/10 p-6">
          <p className="text-sm font-medium text-destructive">We could not process this receipt</p>
          <p className="mt-1 text-sm text-muted-foreground">Your photo is saved.</p>
          <EditToComplete spendId={spendId} />
          <p className="mt-1 text-sm text-muted-foreground">Or retry to read it again.</p>
          {retryFailed && (
            <p className="mt-2 text-sm text-destructive">Could not retry this spend. Try again.</p>
          )}
        </div>
      )}

      {spend.status === "PROCESSED" && (
        <div className="rounded-xl border border-border p-6 space-y-4">
          <div>
            <p className="text-sm text-muted-foreground">Category</p>
            <p className="text-sm font-medium mt-1">{spend.category}</p>
          </div>
          <div>
            <p className="text-sm text-muted-foreground">Amount</p>
            <p className="text-2xl font-bold mt-1">{formatCurrency(spend.amount)}</p>
          </div>
          <div>
            <p className="text-sm text-muted-foreground">Date</p>
            <p className="text-sm font-medium mt-1">{formatDate(spend.spendDate)}</p>
          </div>
          {spend.description && (
            <div>
              <p className="text-sm text-muted-foreground">Description</p>
              <p className="text-sm font-medium mt-1">{spend.description}</p>
            </div>
          )}
        </div>
      )}

      {spend.status === "PROCESSED" && spend.category === "Uncategorized" && (
        <div className="mt-6 rounded-xl border border-border bg-accent/50 p-4 flex items-start justify-between gap-4">
          <div>
            <p className="text-sm font-medium">This spend could not be categorized</p>
            <p className="mt-1 text-sm text-muted-foreground">
              Create a custom rule to improve classification for your future spends.
            </p>
          </div>
          <button
            onClick={() => router.push("/rules")}
            className="shrink-0 px-4 py-2 rounded-lg bg-primary text-primary-foreground text-sm font-medium hover:opacity-90 transition"
          >
            Create new rule for next spends
          </button>
        </div>
      )}

      <div className="mt-6">
        <h2 className="text-lg font-semibold mb-3">Receipt</h2>
        {spend.receiptUrl ? (
          <div className="rounded-xl border border-border overflow-hidden bg-muted">
            {receiptDataUrl ? (
              receiptContentType?.startsWith("image/") ? (
                <img
                  src={receiptDataUrl}
                  alt="Receipt"
                  className="w-full h-auto"
                />
              ) : receiptContentType === "application/pdf" ? (
                <iframe
                  src={receiptDataUrl}
                  title="Receipt"
                  className="w-full h-[600px]"
                />
              ) : (
                <a
                  href={receiptDataUrl}
                  download="receipt"
                  className="block p-8 text-center text-sm text-primary underline"
                >
                  Download receipt
                </a>
              )
            ) : (
              <div className="w-full h-48 flex items-center justify-center">
                <div className="animate-spin w-6 h-6 border-2 border-primary border-t-transparent rounded-full" />
              </div>
            )}
          </div>
        ) : (
          <div className="rounded-xl border border-dashed border-border p-8 text-center">
            <p className="text-sm text-muted-foreground">No receipt uploaded</p>
          </div>
        )}
      </div>

      <NewSpendButton />
    </div>
  );
}
