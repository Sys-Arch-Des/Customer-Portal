import { useEffect, useRef, useState } from 'react';
import type { BookingStay } from '../../bookings/services/bookingService';
import { HttpError } from '../../../shared/http/httpClient';
import {
  reviewService, type MyReview, type ReviewCategory, type ReviewCategoryRating, type ReviewOption,
} from '../services/reviewService';
import { eligible, starGroup, togglePreset, wordCount } from './reviewRules';

export const MAX_COMMENT_CODE_POINTS = 20_000;

export type ReviewTarget =
  | { stay: BookingStay; review?: never; onSaved: () => void }
  | { review: MyReview; stay?: never; onSaved: (review: MyReview) => void };

export function usePresets(category: ReviewCategory, score: number) {
  const [options, setOptions] = useState<ReviewOption[]>();
  const [failed, setFailed] = useState(false);
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    let current = true;
    setFailed(false);
    reviewService.getOptions(category, score).then(result => {
      if (current) setOptions(result.options);
    }).catch(() => {
      if (current) setFailed(true);
    });
    return () => { current = false; };
  }, [category, score, attempt]);
  return { options, failed, retry: () => setAttempt(n => n + 1) };
}

export function useReviewForm(target: ReviewTarget) {
  const [overall, setOverall] = useState(target.review?.overall ?? null);
  const [comment, setComment] = useState(target.review?.comment ?? '');
  const [ratings, setRatings] = useState<ReviewCategoryRating[]>(target.review?.categoryRatings ?? []);
  const [error, setError] = useState('');
  const [blocked, setBlocked] = useState(false);
  const [saving, setSaving] = useState(false);
  const pending = useRef(false);
  const words = wordCount(comment);
  const characters = Array.from(comment.trim()).length;
  const tooLong = characters > MAX_COMMENT_CODE_POINTS;
  const commentInvalid = words > 1000 || tooLong;
  const canSave = !saving && !blocked && overall !== null && !commentInvalid
    && (!target.stay || eligible(target.stay));

  function rate(category: ReviewCategory, score: number | null) {
    setRatings(current => {
      const previous = current.find(item => item.category === category);
      if (previous?.score === score) return current;
      const rest = current.filter(item => item.category !== category);
      if (score === null) return rest;
      const selectedOptionIds = previous && starGroup(previous.score) === starGroup(score)
        ? previous.selectedOptionIds : [];
      return [...rest, { category, score, selectedOptionIds }];
    });
  }

  function toggle(category: ReviewCategory, id: string) {
    setRatings(current => current.map(item => item.category === category
      ? { ...item, selectedOptionIds: togglePreset(item.selectedOptionIds, id) } : item));
  }

  async function save() {
    if (pending.current || !canSave || overall === null) return;
    pending.current = true;
    setSaving(true);
    setError('');
    const values = { overall, comment: comment.trim() || null, categoryRatings: ratings };
    try {
      if (target.review) {
        await reviewService.update(target.review.reviewId, values);
        target.onSaved({ ...target.review, ...values });
      } else {
        const { providerId, bookingId, platformId } = target.stay;
        await reviewService.create(providerId, { ...values, sourceBookingId: bookingId }, { platformId });
        target.onSaved();
      }
    } catch (cause) {
      if (cause instanceof HttpError) {
        setBlocked([403, 404, 409].includes(cause.status));
        setError(cause.error.message);
      } else {
        setError('Could not save your review. Please try again.');
      }
    } finally {
      pending.current = false;
      setSaving(false);
    }
  }

  return { overall, setOverall, comment, setComment, words, tooLong, commentInvalid,
    ratings, rate, toggle, error, blocked, saving, canSave, save };
}
