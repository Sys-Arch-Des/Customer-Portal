import { useLocation, useParams } from 'react-router-dom';
import { CatalogueLayout } from '../modules/search/ui/CatalogueLayout';
import { MyReviewsList } from '../modules/reviews/ui/MyReviewsList';
import { ProviderReviews, WriteReview } from '../modules/reviews/ui/ReviewPages';

export function MyReviewsPage() {
  return <CatalogueLayout><MyReviewsList /></CatalogueLayout>;
}

export function WriteReviewPage() {
  return <CatalogueLayout><WriteReview /></CatalogueLayout>;
}

export function ProviderReviewsPage() {
  const { providerId } = useParams();
  const { search, state } = useLocation();
  const back = providerId && search ? '/providers/' + encodeURIComponent(providerId) + '/rooms' + search : '/search';
  return (
    <CatalogueLayout>
      {providerId && <ProviderReviews key={providerId} providerId={providerId} name={state?.providerName} back={back} />}
    </CatalogueLayout>
  );
}
