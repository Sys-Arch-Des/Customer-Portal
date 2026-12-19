import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { ReviewCardUI } from '../../../headless/review-card';
import { reviewCardStyle } from './reviewCardStyle';
import type { BookingStay } from '../../bookings/services/bookingService';
import { eligible } from '../hooks/reviewRules';
import { useProviderReviews, useReviewStays } from '../hooks/useReviewPages';
import { ReviewForm } from './ReviewForm';

function PageControls({ page, label }: {
  page: { loading: boolean; failed: boolean; retry: () => void; hasMore: boolean; loadMore: () => void };
  label: string;
}) {
  if (page.loading) return <p role="status">Loading {label}…</p>;
  if (page.failed) return <p role="alert">Could not load {label}. <button onClick={page.retry}>Try again</button></p>;
  return page.hasMore ? <button onClick={page.loadMore}>Load more {label}</button> : null;
}

export function WriteReview() {
  const navigate = useNavigate();
  const page = useReviewStays();
  const [stay, setStay] = useState<BookingStay | null>(null);
  const available = page.items.filter(item => eligible(item));

  if (stay) return <ReviewForm target={{ stay, onSaved: () => navigate('/reviews/me', { replace: true }) }}
    onCancel={refresh => {
      if (refresh) page.reload();
      setStay(null);
    }} />;
  return (
    <section className="reviews">
      <Link to="/reviews/me">← My reviews</Link>
      <header className="stay-intro">
        <span>Not reviewed</span>
        <h1>Choose a stay</h1>
        <p>Only stays eligible for a new review appear here.</p>
      </header>
      <ul className="my-reviews__list">
        {available.map(item => (
          <li key={item.bookingId} className="review-card">
            <div><h2>{item.providerName}</h2><p>{item.checkIn} – {item.checkOut}</p></div>
            <button className="review-primary" onClick={() => setStay(item)}>Write a review</button>
          </li>
        ))}
      </ul>
      {!available.length && !page.loading && !page.failed &&
        <p role="status">{page.hasMore ? 'No eligible stays on this page.' : 'No stays are ready to review.'}</p>}
      <PageControls page={page} label="stays" />
    </section>
  );
}

export function ProviderReviews({ providerId, name, back }: { providerId: string; name?: string; back: string }) {
  const page = useProviderReviews(providerId);
  return (
    <section className="reviews">
      <Link to={back}>{back === '/search' ? '← Find a stay' : '← Back to rooms'}</Link>
      <header className="stay-intro">
        <span>Guest reviews</span>
        <h1>{name || 'Property reviews'}</h1>
        <p>Feedback from guests who stayed here.</p>
      </header>
      <ul className="my-reviews__list">
        {page.items.map(review => (
          <li key={review.reviewId}>
            <ReviewCardUI {...review} {...reviewCardStyle} title={review.customerName} />
          </li>
        ))}
      </ul>
      {!page.items.length && !page.loading && !page.failed && <p role="status">No reviews yet.</p>}
      <PageControls page={page} label="reviews" />
    </section>
  );
}
