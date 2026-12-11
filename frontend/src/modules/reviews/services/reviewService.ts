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

export interface ReviewWritePayload {
  bookingId: string;
  overall: number;
  service?: number | null;
  friendliness?: number | null;
  room?: number | null;
  comment?: string | null;
}

/** Every Reviews API operation goes through the shared transport and auth-header policy. */
export const reviewService = {
  getOptions: <T = unknown>() => http.get<T>(API.reviews.options),
  getMine: () => http.get<MyReviewsResult>(API.reviews.mine),
  create: <T = unknown>(providerId: string, payload: ReviewWritePayload) =>
    http.post<T>(API.reviews.forProvider(providerId), payload),
  update: <T = unknown>(reviewId: string, payload: Partial<ReviewWritePayload>) =>
    http.patch<T>(API.reviews.byId(reviewId), payload),
  archive: (reviewId: string) => http.delete<void>(API.reviews.byId(reviewId)),
};
