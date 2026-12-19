import type { ReactNode } from 'react';
import { RatingInputUI } from '../rating-input';
import { useReviewCard } from './useReviewCard';

export interface ReviewCardProps {
  title: string;
  createdAt: string;
  overall: number;
  comment: string | null;
  children?: ReactNode;
  className?: string;
  headingLevel?: 2 | 3 | 4 | 5 | 6;
  classes?: Partial<Record<'main' | 'heading' | 'rating' | 'star' | 'comment' | 'actions', string>>;
}

export function ReviewCardUI({
  title, createdAt, overall, comment, children, className, headingLevel = 2, classes = {},
}: ReviewCardProps) {
  const card = useReviewCard(comment);
  const Heading = `h${headingLevel}` as const;
  return (
    <article className={className}>
      <div className={classes.main}>
        <div className={classes.heading}>
          <Heading>{title}</Heading>
          <time dateTime={createdAt}>{new Date(createdAt).toLocaleDateString()}</time>
        </div>
        <RatingInputUI variant="card" label={overall + ' out of 5 stars'} value={overall}
          className={classes.rating} starClassName={classes.star} />
        {card.body && <p className={classes.comment}>{card.body}</p>}
        {card.canExpand && <button type="button" aria-expanded={card.expanded} onClick={card.toggle}>
          {card.expanded ? 'Show less' : 'Read more'}
        </button>}
      </div>
      {children && <div className={classes.actions}>{children}</div>}
    </article>
  );
}
