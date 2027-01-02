import { bookablePartner } from '../criteria';
import { useState } from 'react';
import { Link, useLocation } from 'react-router-dom';
import { RatingInputUI } from '../../../headless/rating-input';
import { amenities, criteriaQuery, fitsStay, roomTypes, searchError, type Criteria } from '../criteria';
import { usePartnerRoom, useProviderRooms, useRoomDetail } from '../hooks/useCatalogue';
import { useSession } from '../../../state/session/useSession';
import { dates, describe, guests, Photo, Price, Problem } from './CatalogueLayout';
import '../../bookings/ui/bookings.css';

type ListingProps = { id: string; criteria: Criteria };

const unavailable = 'Unavailable for your dates or group size.';

function Gallery({ images, name }: { images: string[]; name: string }) {
  const [index, setIndex] = useState(0);
  return (
    <div className="stay-gallery">
      <Photo key={images[index]} url={images[index]} alt={name + ' photo ' + (index + 1)} />
      {images.length > 1 && (
        <div>
          <button onClick={() => setIndex((index + images.length - 1) % images.length)}>Previous photo</button>
          <span aria-live="polite">{index + 1} / {images.length}</span>
          <button onClick={() => setIndex((index + 1) % images.length)}>Next photo</button>
        </div>
      )}
    </div>
  );
}

export function ProviderRooms({ id, criteria }: ListingProps) {
  const { data, error, retry } = useProviderRooms(id, criteria);
  const query = criteriaQuery(criteria);
  const back = <Link className="stay-back" to={'/search?' + query}>← Back to results</Link>;
  if (!data) return <>{back}{error ? <Problem error={error} retry={retry} /> : <p role="status">Loading rooms…</p>}</>;

  const { rooms, provider } = data;
  return (
    <>
      {back}
      <header className="stay-intro">
        <span>{provider.city} · {provider.country}</span>
        <h1>{provider.name}</h1>
        <p>{describe(provider.amenities, amenities)}</p>
      </header>
      <div className="stay-columns">
        <section>
          <Photo url={provider.logoUrl} alt={provider.name} />
          <h2>{rooms.every(room => fitsStay(room, criteria)) ? 'Available rooms' : 'Rooms'}</h2>
          {!rooms.length && <p role="status">No rooms available for these dates. Try changing your search.</p>}
          {rooms.map(room => (
            <Link className="stay-card stay-room" key={room.roomId}
              to={'/rooms/' + encodeURIComponent(room.roomId) + '?' + query} state={{ providerName: provider.name }}>
              <div className="stay-info">
                <h3>{room.name}</h3>
                <p>{describe([room.roomType], roomTypes)} · Sleeps {room.capacity} per room · {room.availableQuantity} in stock</p>
                <small>{describe(room.amenities, amenities)}</small>
              </div>
              {fitsStay(room, criteria)
                ? <Price rate={room.pricePerNight} criteria={criteria} mode="room" />
                : <p className="stay-unavailable">{unavailable}</p>}
              <span className="stay-action">View details</span>
            </Link>
          ))}
        </section>
        <aside>
          <span>Your search</span>
          <h2>{dates(criteria)}</h2>
          <p>{guests(criteria)}</p>
          <hr />
          <p>Guest rating <strong>{provider.overallRating == null ? 'No ratings yet' : provider.overallRating + ' / 5'}</strong></p>
          {provider.overallRating != null && (
            <RatingInputUI variant="summary" value={provider.overallRating}
              label={provider.overallRating + ' out of 5 stars'} starClassName="review-card__star" />
          )}
          <Link className="stay-back" to={'/providers/' + encodeURIComponent(id) + '/reviews?' + query}
            state={{ providerName: provider.name }}>Read guest reviews</Link>
          <p>Prices are estimates for the selected dates and number of rooms.</p>
        </aside>
      </div>
    </>
  );
}

export function RoomDetail({ id, criteria }: ListingProps) {
  const knownName = useLocation().state?.providerName;
  const { data: room, error, retry, providerName } = useRoomDetail(id, criteria, knownName);
  const { isAuthenticated } = useSession();
  const query = criteriaQuery(criteria);
  const providerPath = room?.providerId && !searchError(criteria)
    ? '/providers/' + encodeURIComponent(room.providerId) + '/rooms?' + query : null;
  const searchPath = searchError(criteria) ? '/search' : '/search?' + query;
  const back = <Link className="stay-back" to={providerPath ?? searchPath}>
    {providerPath ? '← Back to rooms' : '← Find a stay'}
  </Link>;
  if (!room) return <>{back}{error ? <Problem error={error} retry={retry} /> : <p role="status">Loading room…</p>}</>;

  const available = fitsStay(room, criteria);
  const bookPath = '/rooms/' + encodeURIComponent(room.roomId) + '/book?' + query;
  return (
    <>
      {back}
      <header className="stay-intro">
        <span>{providerName || 'Room details'}</span>
        <h1>{room.name}</h1>
        <p>{room.description}</p>
      </header>
      <div className="stay-columns">
        <section>
          <Gallery images={room.images ?? []} name={room.name} />
          <h2>Room details</h2>
          <p>{describe([room.roomType], roomTypes)} · Sleeps {room.capacity} per room</p>
          <p>{room.branchAddress}</p>
          {!!room.amenities?.length && <>
            <hr />
            <h3>Included with your stay</h3>
            <p>{describe(room.amenities, amenities)}</p>
          </>}
        </section>
        <aside>
          <span>Your stay</span>
          <h2>{providerName || room.name}</h2>
          <p>{dates(criteria)}</p>
          <p>{guests(criteria)}</p>
          <hr />
          {available ? <>
            <p>Estimated total for your stay</p>
            <Price rate={room.pricePerNight} criteria={criteria} mode="detail" />
            <p>{room.availableQuantity} available</p>
          </> : <p role="status">{unavailable}</p>}
          <div className="stay-aside-actions">
            {available && (
              <Link className="bk-button bk-button--primary" to={bookPath} state={{ providerName }}>
                Select rooms and guests
              </Link>
            )}
            <Link className="bk-button" to={searchPath}>Change search</Link>
            {available && !isAuthenticated && (
              <section className="bk-notice">
                <h2>Booking as a guest</h2>
                <p>Sign in before requesting a quote so you can manage payment and booking status.</p>
                <div className="bk-actions">
                  <Link className="bk-button" to={bookPath} state={{ providerName }}>Sign in</Link>
                </div>
              </section>
            )}
          </div>
        </aside>
      </div>
    </>
  );
}

export function PartnerDetail({ id, platformId, criteria }: ListingProps & { platformId: string }) {
  const { data: room, error, retry } = usePartnerRoom(id, platformId, criteria);
  const back = <Link className="stay-back" to={'/search?' + criteriaQuery(criteria)}>← Back to results</Link>;
  if (!room) return <>{back}{error ? <Problem error={error} retry={retry} /> : <p role="status">Loading room…</p>}</>;

  const rules = room.bookingRules;
  const limits = [
    ['Minimum nights', rules?.minNights], ['Maximum nights', rules?.maxNights],
    ['Minimum advance notice (hours)', rules?.minLeadTimeHours],
    ['Maximum advance booking (days)', rules?.maxLeadTimeDays], ['Maximum rooms', rules?.maxQuantity],
  ].filter(([, value]) => value != null);
  return (
    <>
      {back}
      <header className="stay-intro">
        <span>Partner property · {room.providerName}</span>
        <h1>{room.roomName}</h1>
        {room.description && <p>{room.description}</p>}
      </header>
      <div className="stay-columns">
        <section>
          <Gallery images={room.images ?? []} name={room.roomName} />
          <h2>Room details</h2>
          <p>{describe([room.roomType], roomTypes)} · Sleeps {room.capacity} per room
            {room.sizeSqm != null && <> · {room.sizeSqm} m²</>}</p>
          <p>{[room.address?.line, room.address?.district, room.cityName, room.country].filter(Boolean).join(', ')}</p>
          {room.checkInTime && <p>Check-in {room.checkInTime} · {room.propertyTimeZone}</p>}
          {room.checkOutTime && <p>Check-out {room.checkOutTime} · {room.propertyTimeZone}</p>}
          {!!room.amenities?.length && <p>{describe(room.amenities, amenities)}</p>}
          {!!limits.length && <>
            <h3>Booking rules</h3>
            <ul>{limits.map(([label, value]) => <li key={label}>{label} · {value}</li>)}</ul>
          </>}
        </section>
        <aside>
          <span>Your stay</span>
          <h2>{room.providerName}</h2>
          <p>{dates(criteria)}</p>
          <p>{guests(criteria)}</p>
          <hr />
          {fitsStay(room, criteria) ? <>
            <p>Estimated total for your stay</p>
            <Price rate={room.priceHintPerNight} criteria={criteria} mode="detail" />
            <p>{room.availableQuantity} available</p>
            {bookablePartner(platformId) && <Link className="bk-button bk-button--primary"
              to={'/rooms/' + encodeURIComponent(id) + '/book?' + criteriaQuery(criteria) + '&platformId=' + platformId}>
              Select rooms and guests
            </Link>}
          </> : <p role="status">{unavailable}</p>}
        </aside>
      </div>
    </>
  );
}
