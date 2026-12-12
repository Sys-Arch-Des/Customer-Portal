import { API } from '../../../shared/config/api';
import { http } from '../../../shared/http/httpClient';

export interface MyReview {
  reviewId: string;
  providerId: string;
  providerName: string;
  overall: number;
  comment: string | null;
  createdAt: string;
}

export interface MyReviewsResult {
  items: MyReview[];
  nextCursor: string | null;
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
  getMine: (options: { cursor?: string | null; limit?: number } = {}) => {
    const query = new URLSearchParams();
    if (options.cursor) query.set('cursor', options.cursor);
    if (options.limit !== undefined) query.set('limit', String(options.limit));
    const queryString = query.toString();
    const path = queryString ? `${API.reviews.mine}?${queryString}` : API.reviews.mine;
    return http.get<MyReviewsResult>(path);
  },
  create: <T = unknown>(providerId: string, payload: ReviewWritePayload) =>
    http.post<T>(API.reviews.forProvider(providerId), payload),
  update: <T = unknown>(reviewId: string, payload: ReviewUpdatePayload) =>
    http.patch<T>(API.reviews.byId(reviewId), payload),
  archive: (reviewId: string) => http.delete<void>(API.reviews.byId(reviewId)),
};
