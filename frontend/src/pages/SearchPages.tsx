import { useMemo } from 'react';
import { Link, useLocation, useParams } from 'react-router-dom';
import { readCriteria, searchError, validStay } from '../modules/search/criteria';
import { CatalogueLayout } from '../modules/search/ui/CatalogueLayout';
import { SearchForm, ProviderResults } from '../modules/search/ui/FindStay';
import { PartnerDetail, ProviderRooms, RoomDetail } from '../modules/search/ui/RoomViews';

function useCriteria() {
  const { search, key } = useLocation();
  const criteria = useMemo(() => readCriteria(new URLSearchParams(search)), [search]);
  return { criteria, key, submitted: Boolean(search) };
}

export function SearchPage() {
  const { criteria, key, submitted } = useCriteria();
  return (
    <CatalogueLayout>
      <header className="stay-intro">
        <span>Room search</span>
        <h1>Find a stay</h1>
        <p>Search by destination, dates and guests. Compare rooms and guest ratings.</p>
      </header>
      <SearchForm key={'form-' + key} initial={criteria} submitted={submitted} />
      {submitted && !searchError(criteria) && <ProviderResults key={key} criteria={criteria} />}
    </CatalogueLayout>
  );
}

function MissingStay() {
  return <p role="alert">Choose your stay dates and destination first. <Link to="/search">Find a stay</Link></p>;
}

export function ProviderRoomsPage() {
  const { criteria, key } = useCriteria();
  const { providerId } = useParams();
  return (
    <CatalogueLayout>
      {providerId && !searchError(criteria)
        ? <ProviderRooms key={key} id={providerId} criteria={criteria} />
        : <MissingStay />}
    </CatalogueLayout>
  );
}

export function RoomDetailPage() {
  const { criteria, key } = useCriteria();
  const { roomId } = useParams();
  const platformId = new URLSearchParams(useLocation().search).get('platformId');
  return (
    <CatalogueLayout>
      {roomId && validStay(criteria)
        ? platformId === null
          ? <RoomDetail key={key} id={roomId} criteria={criteria} />
          : platformId && !searchError(criteria)
            ? <PartnerDetail key={key} id={roomId} platformId={platformId} criteria={criteria} />
            : <MissingStay />
        : <MissingStay />}
    </CatalogueLayout>
  );
}
