import { useMemo, useState } from 'react';
import { Link } from 'react-router-dom';
import { useButton } from '../../../headless/button/useButton';
import { RatingInputUI } from '../../../headless/rating-input/RatingInputUI';
import { useSelect, type SelectOption } from '../../../headless/select/useSelect';
import { useTextField } from '../../../headless/text-field/useTextField';
import { useMyReviews } from '../hooks/useMyReviews';
import type { MyReview } from '../services/reviewService';
import './my-reviews.css';

const ratingOptions: SelectOption[] = [
  { value: 'all', label: 'All ratings' },
  ...[5, 4, 3, 2, 1].map((rating) => ({ value: String(rating), label: `${rating} stars` })),
];

function ArchiveButton({ review, busy, onArchive }: {
  review: MyReview;
  busy: boolean;
  onArchive: (reviewId: string) => void;
}) {
  const button = useButton({
    disabled: busy,
    loading: busy,
    onPress: () => onArchive(review.reviewId),
  });

  return (
    <button {...button} className="review-card__archive">
      {busy ? 'Archiving…' : 'Archive review'}
    </button>
  );
}

export function MyReviewsList() {
  const { reviews, loading, loadingMore, hasMore, error, archivingReviewId, reload, loadMore, archive } = useMyReviews();
  const [query, setQuery] = useState('');
  const [rating, setRating] = useState('all');
  const searchField = useTextField({
    id: 'review-search',
    name: 'review-search',
    type: 'search',
    value: query,
    onValueChange: setQuery,
  });
  const ratingSelect = useSelect({ value: rating, onValueChange: setRating, options: ratingOptions });
  const retryButton = useButton({ onPress: () => void reload() });
  const loadMoreButton = useButton({ loading: loadingMore, onPress: () => void loadMore() });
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

  return (
    <section className="my-reviews" aria-labelledby="my-reviews-title">
      <header className="my-reviews__header">
        <div>
          <p className="my-reviews__eyebrow">Your stays</p>
          <h1 id="my-reviews-title">My reviews</h1>
          <p>Read and manage the feedback you have shared.</p>
        </div>
        <Link className="my-reviews__back" to="/">RoomScanner home</Link>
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
          <span>{error}</span>
          <button {...retryButton} className="my-reviews__retry">Try again</button>
        </div>
      )}

      {loading ? (
        <p className="my-reviews__status" role="status">Loading your reviews…</p>
      ) : error && reviews.length === 0 ? null
      : visibleReviews.length === 0 ? (
        <p className="my-reviews__empty">No reviews match these filters.</p>
      ) : (
        <ul className="my-reviews__list">
          {visibleReviews.map((review) => (
            <li className="review-card" key={review.reviewId}>
              <div className="review-card__main">
                <div className="review-card__heading">
                  <h2>{review.providerName}</h2>
                  <time dateTime={review.createdAt}>{new Date(review.createdAt).toLocaleDateString()}</time>
                </div>
                <RatingInputUI
                  label={`${review.overall} out of 5 stars`}
                  value={review.overall}
                  readOnly
                  className="review-card__rating"
                  starClassName="review-card__star"
                />
                {review.comment && <p className="review-card__comment">{review.comment}</p>}
              </div>
              <ArchiveButton
                review={review}
                busy={archivingReviewId === review.reviewId}
                onArchive={(reviewId) => void archive(reviewId)}
              />
            </li>
          ))}
        </ul>
      )}
      {!loading && hasMore && (
        <button {...loadMoreButton} className="my-reviews__load-more">
          {loadingMore ? 'Loading more…' : 'Load more reviews'}
        </button>
      )}
    </section>
  );
}
