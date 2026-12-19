import { useState, type ReactNode } from 'react';
import { RatingInputUI } from '../rating-input';

function useReviewCard(comment: string | null) {
  const [expanded, setExpanded] = useState(false);
  const text = Array.from(comment ?? '');
  return {
    expanded,
    canExpand: text.length > 320,
    body: expanded || text.length <= 320 ? comment : text.slice(0, 320).join('') + '…',
    toggle: () => setExpanded(value => !value),
  };
}

/** The caller supplies the display identity and any permitted actions. */
export function ReviewCard({ title, createdAt, overall, comment, children }: {
  title: string;
  createdAt: string;
  overall: number;
  comment: string | null;
  children?: ReactNode;
}) {
  const card = useReviewCard(comment);
  return (
    <article className="review-card">
      <div className="review-card__main">
        <div className="review-card__heading">
          <h2>{title}</h2>
          <time dateTime={createdAt}>{new Date(createdAt).toLocaleDateString()}</time>
        </div>
        <RatingInputUI variant="card" label={overall + ' out of 5 stars'} value={overall}
          className="review-card__rating" starClassName="review-card__star" />
        {card.body && <p className="review-card__comment">{card.body}</p>}
        {card.canExpand && <button type="button" aria-expanded={card.expanded} onClick={card.toggle}>
          {card.expanded ? 'Show less' : 'Read more'}
        </button>}
      </div>
      {children && <div className="review-card__actions">{children}</div>}
    </article>
  );
}
