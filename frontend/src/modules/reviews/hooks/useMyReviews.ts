import { useCallback, useEffect, useRef, useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { reviewService, type MyReview } from '../services/reviewService';

type ReviewError =
  | { operation: 'reload' | 'loadMore'; message: string }
  | { operation: 'archive'; message: string; review: MyReview };

function messageFor(error: unknown): string {
  if (error instanceof HttpError) return error.error.message;
  return 'Reviews could not be loaded. Please try again.';
}

/** Review-list state and service orchestration; presentation stays in the page. */
export function useMyReviews() {
  const [reviews, setReviews] = useState<MyReview[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadingMore, setLoadingMore] = useState(false);
  const [nextCursor, setNextCursor] = useState<string | null>(null);
  const [error, setError] = useState<ReviewError | null>(null);
  const [archivingReviewId, setArchivingReviewId] = useState<string | null>(null);
  const archiveInProgress = useRef(false);

  const reload = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const result = await reviewService.getMine();
      setReviews(result.items);
      setNextCursor(result.nextCursor);
    } catch (cause) {
      setError({ operation: 'reload', message: messageFor(cause) });
    } finally {
      setLoading(false);
    }
  }, []);

  const loadMore = useCallback(async () => {
    if (!nextCursor || loadingMore) return;
    setLoadingMore(true);
    setError(null);
    try {
      const result = await reviewService.getMine({ cursor: nextCursor });
      setReviews((current) => {
        const seen = new Set(current.map((review) => review.reviewId));
        const appended: MyReview[] = [];
        for (const review of result.items) {
          if (!seen.has(review.reviewId)) {
            seen.add(review.reviewId);
            appended.push(review);
          }
        }
        return [...current, ...appended];
      });
      setNextCursor(result.nextCursor);
    } catch (cause) {
      setError({ operation: 'loadMore', message: messageFor(cause) });
    } finally {
      setLoadingMore(false);
    }
  }, [loadingMore, nextCursor]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const archive = useCallback(async (review: MyReview) => {
    if (archiveInProgress.current) return false;
    archiveInProgress.current = true;
    const { reviewId } = review;
    const removeRow = () => setReviews((current) => current.filter((item) => item.reviewId !== reviewId));
    setArchivingReviewId(reviewId);
    setError(null);
    try {
      await reviewService.archive(reviewId);
      removeRow();
      return true;
    } catch (cause) {
      if (cause instanceof HttpError && cause.status === 404 && cause.error.code === 'REVIEW_NOT_FOUND') {
        // A prior attempt may have succeeded. Reconcile the list without claiming a new archive.
        removeRow();
        return false;
      }
      setError({
        operation: 'archive',
        review,
        message: cause instanceof HttpError ? cause.error.message : 'Could not archive this review. Please try again.',
      });
      return false;
    } finally {
      archiveInProgress.current = false;
      setArchivingReviewId(null);
    }
  }, []);

  function replaceReview(saved: MyReview) {
    setReviews(current => current.map(item => item.reviewId === saved.reviewId ? saved : item));
    setError(null);
  }

  return { reviews, replaceReview, loading, loadingMore, hasMore: nextCursor !== null, error, archivingReviewId, reload, loadMore, archive };
}
