import { RatingInputUI } from '../../../headless/rating-input';
import { MAX_COMMENT_CODE_POINTS, usePresets, useReviewForm, type ReviewTarget } from '../hooks/useReviewForm';
import type { ReviewCategory, ReviewCategoryRating } from '../services/reviewService';
import './my-reviews.css';

const categories: Record<ReviewCategory, string> = {
  SERVICE: 'Service', FRIENDLINESS: 'Friendliness', ROOM: 'Room comfort',
};

function Presets({ rating, toggle }: { rating: ReviewCategoryRating; toggle: (id: string) => void }) {
  const { category, score, selectedOptionIds } = rating;
  const { options, failed, retry } = usePresets(category, score);
  if (failed) return <p role="alert">Feedback options unavailable. <button type="button" onClick={retry}>Retry</button></p>;
  if (!options) return <p role="status">Loading options…</p>;
  return (
    <div className="review-presets" role="group" aria-label={categories[category] + ' feedback'}>
      {options.map(({ optionId, label }) => {
        const selected = selectedOptionIds.includes(optionId);
        return <button type="button" key={optionId} aria-pressed={selected}
          disabled={!selected && selectedOptionIds.length >= 2} onClick={() => toggle(optionId)}>{label}</button>;
      })}
    </div>
  );
}

export function ReviewForm({ target, onCancel }: { target: ReviewTarget; onCancel: (refresh: boolean) => void }) {
  const form = useReviewForm(target);
  const { stay, review } = target;
  return (
    <section className="reviews">
      <header className="stay-intro">
        <span>Your stay</span>
        <h1>{review ? 'Edit review' : 'Write a review'}</h1>
        <p>Your review helps other guests choose a stay that fits them.</p>
      </header>
      <div className="review-columns">
        <form onSubmit={event => { event.preventDefault(); void form.save(); }}>
          <fieldset className="review-panel" disabled={form.saving}>
            <strong>Overall rating</strong>
            <RatingInputUI variant="form" label="Overall rating" value={form.overall} onChange={form.setOverall}
              className="review-overall" starClassName="review-card__star" />
            <p>Optional ratings · Choose up to two highlights per category.</p>
            {(Object.keys(categories) as ReviewCategory[]).map(category => {
              const rating = form.ratings.find(item => item.category === category);
              return (
                <div className="review-category" key={category}>
                  <div className="review-row">
                    <span>{categories[category]}</span>
                    {rating && <button type="button" aria-label={'Clear ' + categories[category]}
                      onClick={() => form.rate(category, null)}>Clear</button>}
                    <RatingInputUI label={categories[category]} variant="form" value={rating?.score ?? null}
                      onChange={score => form.rate(category, score)} starClassName="review-card__star" />
                  </div>
                  {rating && <Presets key={rating.score} rating={rating} toggle={id => form.toggle(category, id)} />}
                </div>
              );
            })}
            <label htmlFor="review-comment">Your comments (optional)</label>
            <textarea id="review-comment" rows={4} value={form.comment}
              aria-describedby={form.tooLong ? 'word-count comment-limit' : 'word-count'}
              aria-invalid={form.commentInvalid} placeholder="Tell other travellers about your stay…"
              onChange={event => form.setComment(event.target.value)} />
            <p id="word-count">
              {form.words.toLocaleString('en-US')} / 1,000 words · Your review will be public.
            </p>
            {form.tooLong && (
              <p id="comment-limit" role="alert">
                Shorten your comment to {MAX_COMMENT_CODE_POINTS.toLocaleString('en-US')} characters or fewer.
              </p>
            )}
            {form.error && <p role="alert">{form.error}</p>}
            <div className="review-row">
              <button type="button" onClick={() => onCancel(form.blocked)}>
                {form.blocked ? 'Refresh list' : 'Cancel'}
              </button>
              <button className="review-primary" type="submit" disabled={!form.canSave}>
                {form.saving ? 'Saving…' : review ? 'Save changes' : 'Publish review'}
              </button>
            </div>
          </fieldset>
        </form>
        <aside className="review-panel">
          <small>Reviewing this stay</small>
          <h2>{review?.providerName ?? stay?.providerName}</h2>
          {stay && <p>{stay.checkIn} – {stay.checkOut}</p>}
          <hr />
          <p>You can edit or archive your published review from My reviews.</p>
        </aside>
      </div>
    </section>
  );
}
