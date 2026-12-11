import { useCallback, useEffect, useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { reviewService, type MyReview } from '../services/reviewService';

function messageFor(error: unknown): string {
  if (error instanceof HttpError) return error.error.message;
  return 'Reviews could not be loaded. Please try again.';
}

/** Review-list state and service orchestration; presentation stays in the page. */
export function useMyReviews() {
  const [reviews, setReviews] = useState<MyReview[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [archivingReviewId, setArchivingReviewId] = useState<string | null>(null);

  const reload = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const result = await reviewService.getMine();
      setReviews(result.items);
    } catch (cause) {
      setError(messageFor(cause));
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void reload();
  }, [reload]);

  const archive = useCallback(async (reviewId: string) => {
    setArchivingReviewId(reviewId);
    setError(null);
    try {
      await reviewService.archive(reviewId);
      setReviews((current) => current.filter((review) => review.reviewId !== reviewId));
    } catch (cause) {
      setError(messageFor(cause));
    } finally {
      setArchivingReviewId(null);
    }
  }, []);

  return { reviews, loading, error, archivingReviewId, reload, archive };
}
