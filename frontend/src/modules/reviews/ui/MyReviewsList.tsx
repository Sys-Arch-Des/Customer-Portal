import { useEffect, useMemo, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { useButton } from '../../../headless/button/useButton';
import { ReviewCardUI } from '../../../headless/review-card';
import { reviewCardStyle } from './reviewCardStyle';
import { useSelect, type SelectOption } from '../../../headless/select/useSelect';
import { useTextField } from '../../../headless/text-field/useTextField';
import { useMyReviews } from '../hooks/useMyReviews';
import type { MyReview } from '../services/reviewService';
import { ReviewForm } from './ReviewForm';
import '../../../shared/styles/auth-fonts.css';
import './my-reviews.css';

const ratingOptions: SelectOption[] = [
  { value: 'all', label: 'All ratings' },
  ...[5, 4, 3, 2, 1].map((rating) => ({ value: String(rating), label: `${rating} stars` })),
];

function ArchiveButton({ disabled, busy, onRequestArchive }: {
  disabled: boolean;
  busy: boolean;
  onRequestArchive: () => void;
}) {
  const button = useButton({
    disabled,
    loading: busy,
    onPress: onRequestArchive,
  });

  return (
    <button {...button} className="review-card__archive">
      {busy ? 'Archiving…' : 'Archive review'}
    </button>
  );
}

export function MyReviewsList() {
  const { reviews, replaceReview, loading, loadingMore, hasMore, error, archivingReviewId, reload, loadMore, archive } = useMyReviews();
  const [editing, setEditing] = useState<MyReview | null>(null);
  const [query, setQuery] = useState('');
  const [rating, setRating] = useState('all');
  const [reviewToArchive, setReviewToArchive] = useState<MyReview | null>(null);
  const [archiveConfirmed, setArchiveConfirmed] = useState(false);
  const archiveDialog = useRef<HTMLDialogElement>(null);
  const keepReview = useRef<HTMLButtonElement>(null);
  const archivePending = archivingReviewId !== null;

  useEffect(() => {
    const dialog = archiveDialog.current;
    if (!dialog) return;
    if (reviewToArchive && !dialog.open) {
      dialog.showModal();
      keepReview.current?.focus();
    } else if (!reviewToArchive && dialog.open) {
      dialog.close();
    }
  }, [reviewToArchive]);

  function requestArchive(review: MyReview) {
    setArchiveConfirmed(false);
    setReviewToArchive(review);
  }

  async function confirmArchive() {
    if (!reviewToArchive) return;
    setReviewToArchive(null);
    setArchiveConfirmed(await archive(reviewToArchive));
  }

  function retry() {
    if (!error) return;
    switch (error.operation) {
      case 'archive': return requestArchive(error.review);
      case 'loadMore': return void loadMore();
      case 'reload': return void reload();
    }
  }

  const searchField = useTextField({
    id: 'review-search',
    name: 'review-search',
    type: 'search',
    value: query,
    onValueChange: setQuery,
  });
  const ratingSelect = useSelect({ value: rating, onValueChange: setRating, options: ratingOptions });
  const retryButton = useButton({ disabled: archivePending || loadingMore, loading, onPress: retry });
  const loadMoreButton = useButton({ disabled: archivePending, loading: loadingMore, onPress: () => void loadMore() });
  const searchInputProps = {
    id: searchField.id,
    name: searchField.name,
    type: searchField.type,
    value: searchField.value,
    disabled: searchField.disabled,
    readOnly: searchField.readOnly,
    required: searchField.required,
    maxLength: searchField.maxLength,
    'aria-invalid': searchField['aria-invalid'],
    onChange: searchField.onChange,
    onBlur: searchField.onBlur,
  };
  const ratingSelectProps = {
    value: ratingSelect.value,
    disabled: ratingSelect.disabled,
    required: ratingSelect.required,
    'aria-invalid': ratingSelect['aria-invalid'],
    onChange: ratingSelect.onChange,
    onBlur: ratingSelect.onBlur,
  };

  const visibleReviews = useMemo(() => {
    const normalizedQuery = query.trim().toLocaleLowerCase();
    return reviews.filter((review) => {
      const matchesName = review.providerName.toLocaleLowerCase().includes(normalizedQuery);
      const matchesRating = rating === 'all' || review.overall === Number(rating);
      return matchesName && matchesRating;
    });
  }, [query, rating, reviews]);

  if (editing) return (
    <ReviewForm target={{ review: editing, onSaved: saved => {
      replaceReview(saved);
      setEditing(null);
    } }} onCancel={refresh => {
      if (refresh) void reload();
      setEditing(null);
    }} />
  );

  return (
    <section className="reviews my-reviews" aria-labelledby="my-reviews-title">
      <header className="my-reviews__header">
        <div>
          <p className="my-reviews__eyebrow">Your stays</p>
          <h1 id="my-reviews-title">My reviews</h1>
          <p>Read and manage the feedback you have shared.</p>
        </div>
        <Link className="review-primary" to="/reviews/new">Write a review</Link>
      </header>

      <div className="my-reviews__filters" aria-label="Filter reviews">
        <label className="my-reviews__field" htmlFor={searchField.id}>
          <span>Provider</span>
          <input {...searchInputProps} placeholder="Search providers" />
        </label>
        <label className="my-reviews__field" htmlFor="rating-filter">
          <span>Rating</span>
          <select {...ratingSelectProps} id="rating-filter">
            {ratingOptions.map((option) => (
              <option key={option.value} value={option.value} disabled={option.disabled}>
                {option.label}
              </option>
            ))}
          </select>
        </label>
      </div>

      {error && (
        <div className="my-reviews__error" role="alert">
          <span>{error.message}</span>
          <button {...retryButton} className="my-reviews__retry">Try again</button>
        </div>
      )}
      {archiveConfirmed && <p className="my-reviews__status" role="status">Your review was archived.</p>}

      {loading ? (
        <p className="my-reviews__status" role="status">Loading your reviews…</p>
      ) : error && reviews.length === 0 ? null
      : visibleReviews.length === 0 ? (
        <p className="my-reviews__empty" role="status">
          {hasMore ? 'No loaded reviews match these filters. Load more reviews to keep looking.'
            : 'No reviews match these filters.'}
        </p>
      ) : (
        <ul className="my-reviews__list">
          {visibleReviews.map((review) => (
            <li key={review.reviewId}>
              <ReviewCardUI {...review} {...reviewCardStyle} title={review.providerName}>
                <button type="button" disabled={archivePending || loadingMore}
                  onClick={() => { setArchiveConfirmed(false); setEditing(review); }}>Edit review</button>
                <ArchiveButton
                  disabled={archivePending || loadingMore}
                  busy={archivingReviewId === review.reviewId}
                  onRequestArchive={() => requestArchive(review)}
                />
              </ReviewCardUI>
            </li>
          ))}
        </ul>
      )}
      {!loading && hasMore && (
        <button {...loadMoreButton} className="my-reviews__load-more">
          {loadingMore ? 'Loading more…' : 'Load more reviews'}
        </button>
      )}
      <dialog
        ref={archiveDialog}
        className="review-archive"
        aria-labelledby="review-archive-title"
        aria-describedby="review-archive-description"
        onCancel={(event) => {
          event.preventDefault();
          setReviewToArchive(null);
        }}
        onClick={(event) => {
          if (event.target === event.currentTarget) setReviewToArchive(null);
        }}
      >
        <div className="review-archive__content">
          <h2 id="review-archive-title">Archive this review?</h2>
          <p id="review-archive-description">
            Your review for {reviewToArchive?.providerName} will be hidden from the property page and your active reviews.
          </p>
          <div className="review-archive__actions">
            <button ref={keepReview} type="button" onClick={() => setReviewToArchive(null)}>Keep review</button>
            <button className="review-archive__confirm" type="button" onClick={() => void confirmArchive()}>
              Archive review
            </button>
          </div>
        </div>
      </dialog>
    </section>
  );
}
