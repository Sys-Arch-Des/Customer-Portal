import type { ReviewCardProps } from '../../../headless/review-card';

export const reviewCardStyle = {
  className: 'review-card',
  headingLevel: 2,
  classes: {
    main: 'review-card__main',
    heading: 'review-card__heading',
    rating: 'review-card__rating',
    star: 'review-card__star',
    comment: 'review-card__comment',
    actions: 'review-card__actions',
  },
} satisfies Pick<ReviewCardProps, 'className' | 'headingLevel' | 'classes'>;
