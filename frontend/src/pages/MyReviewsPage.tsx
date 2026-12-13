import { MyReviewsList } from '../modules/reviews/ui/MyReviewsList';

/** Route-level composition stays separate from the Reviews business module. */
export function MyReviewsPage() {
  return (
    <main className="page">
      <MyReviewsList />
    </main>
  );
}
