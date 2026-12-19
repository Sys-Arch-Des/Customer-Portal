import { API } from '../../../shared/config/api';
import { http } from '../../../shared/http/httpClient';

export interface MyReview {
  reviewId: string;
  providerId: string;
  providerName: string;
  categoryRatings: ReviewCategoryRating[];
  overall: number;
  comment: string | null;
  createdAt: string;
}

export interface PublicReview {
  reviewId: string;
  customerName: string;
  overall: number;
  comment: string | null;
  createdAt: string;
}

interface ReviewPage<T> {
  items: T[];
  nextCursor: string | null;
}

export type MyReviewsResult = ReviewPage<MyReview>;
type PageInput = { cursor?: string | null; limit?: number };
type ProviderScope = { platformId?: string };

function reviewUrl(path: string, options: PageInput & ProviderScope) {
  const query = new URLSearchParams();
  if (options.platformId !== undefined) query.set('platformId', options.platformId);
  if (options.cursor) query.set('cursor', options.cursor);
  if (options.limit !== undefined) query.set('limit', String(options.limit));
  return query.size ? `${path}?${query}` : path;
}

export type ReviewCategory = 'SERVICE' | 'FRIENDLINESS' | 'ROOM';
export type ReviewStarGroup = '1-2' | '3' | '4-5';

export interface ReviewOption {
  optionId: string;
  label: string;
}

export interface ReviewOptionsResult {
  category: ReviewCategory;
  starGroup: ReviewStarGroup;
  options: ReviewOption[];
}

export interface ReviewWritePayload {
  sourceBookingId: string;
  overall: number;
  comment?: string | null;
  categoryRatings: ReviewCategoryRating[];
}

export interface ReviewCategoryRating {
  category: ReviewCategory;
  score: number;
  selectedOptionIds: string[];
}

export type ReviewUpdatePayload = Partial<Omit<ReviewWritePayload, 'sourceBookingId'>>;

/** Every Reviews API operation goes through the shared transport and auth-header policy. */
export const reviewService = {
  getOptions: (category: ReviewCategory, stars: number) => {
    const query = new URLSearchParams({ category, stars: String(stars) });
    return http.get<ReviewOptionsResult>(`${API.reviews.options}?${query.toString()}`);
  },
  getMine: (options: PageInput = {}) =>
    http.get<MyReviewsResult>(reviewUrl(API.reviews.mine, options)),
  getForProvider: (providerId: string, options: PageInput & ProviderScope = {}) =>
    http.get<ReviewPage<PublicReview>>(reviewUrl(API.reviews.forProvider(providerId), options)),
  create: <T = unknown>(providerId: string, payload: ReviewWritePayload, scope: ProviderScope = {}) =>
    http.post<T>(reviewUrl(API.reviews.forProvider(providerId), scope), payload),
  update: <T = unknown>(reviewId: string, payload: ReviewUpdatePayload) =>
    http.patch<T>(API.reviews.byId(reviewId), payload),
  archive: (reviewId: string) => http.delete<void>(API.reviews.byId(reviewId)),
};
