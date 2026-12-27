import { useEffect, useRef } from 'react';
import { Link } from 'react-router-dom';
import { useButton } from '../../../headless/button/useButton';
import { amenities, clock, criteriaQuery, nextDay, roomTypes, type Criteria } from '../criteria';
import { useProviderSearch } from '../hooks/useCatalogue';
import { useSearchForm } from '../hooks/useSearchForm';
import { dates, describe, guests, Photo, Price, Problem } from './CatalogueLayout';

export function SearchForm({ initial, submitted = false }: { initial: Criteria; submitted?: boolean }) {
  const { destination, query, error, submit } = useSearchForm(initial, submitted);
  const search = useButton({ type: 'submit' });
  const today = clock.today();
  return (
    <form className="stay-search" onSubmit={submit} role="search" aria-label="Find a stay">
      <div className="stay-fields">
        <label>City
          <input name="city" placeholder="City or city code" value={destination.value}
            onChange={destination.onChange} required />
        </label>
        <label>Country code
          <input name="country" defaultValue={initial.country} required pattern="[A-Za-z]{2}" maxLength={2} />
        </label>
        <label>Check-in<input name="checkIn" type="date" defaultValue={initial.checkIn} min={today} required /></label>
        <label>Check-out
          <input name="checkOut" type="date" defaultValue={initial.checkOut} min={nextDay(today)} required />
        </label>
        <div className="stay-guests">
          <label>Adults<input name="adults" type="number" min="1" defaultValue={initial.adults} required /></label>
          <label>Children<input name="children" type="number" min="0" defaultValue={initial.children} required /></label>
          <label>Rooms<input name="rooms" type="number" min="1" defaultValue={initial.rooms} required /></label>
        </div>
        <button className="stay-action" {...search}>Search stays</button>
      </div>
      <div className="stay-options">
        <label>Keyword
          <input name="q" placeholder="Property name" value={query.value} onChange={query.onChange} />
        </label>
        {(['roomTypes', 'amenities'] as const).map(group => (
          <fieldset key={group}>
            <legend>{group === 'roomTypes' ? 'Room type' : 'Services'}</legend>
            {Object.entries(group === 'roomTypes' ? roomTypes : amenities).map(([key, label]) => (
              <label key={key}>
                <input type="checkbox" name={group} value={key} defaultChecked={initial[group].includes(key)} />
                <span>{label}</span>
              </label>
            ))}
          </fieldset>
        ))}
      </div>
      {error && <p className="stay-problem" role="alert">{error}</p>}
    </form>
  );
}

export function ProviderResults({ criteria }: { criteria: Criteria }) {
  const { items, more, button, error, loading, load } = useProviderSearch(criteria);
  const query = criteriaQuery(criteria);
  const results = useRef<HTMLElement>(null);
  useEffect(() => {
    // On narrow screens the form can fill the viewport.
    if (window.innerWidth <= 760) results.current?.scrollIntoView({ block: 'start' });
  }, []);
  return (
    <section ref={results} className="stay-results" aria-label="Search results">
      <h2>Stay results · {dates(criteria)} · {guests(criteria)}</h2>
      {items.map(provider => (
        <Link className="stay-card" key={provider.providerId}
          to={'/providers/' + encodeURIComponent(provider.providerId) + '/rooms?' + query}>
          <Photo url={provider.logoUrl} alt="" />
          <div className="stay-info">
            <h3>{provider.name}</h3>
            <p>{[provider.category?.replaceAll('_', ' '), provider.overallRating != null && provider.overallRating + ' / 5',
              describe(provider.roomTypes, roomTypes)].filter(Boolean).join(' · ')}</p>
            <small>{describe(provider.amenities, amenities)}</small>
          </div>
          <Price rate={provider.minPricePerNight} criteria={criteria} mode="provider" />
          <span className="stay-action">View rooms</span>
        </Link>
      ))}
      {loading && <p role="status">{items.length ? 'Loading more stays…' : 'Finding stays…'}</p>}
      {error && <Problem error={error} retry={load} />}
      {!loading && !error && (more
        ? <button ref={button} className="stay-more" onClick={load}>Load more stays</button>
        : <p role="status">{items.length ? 'No more results' : 'No providers found. Try other dates or fewer filters.'}</p>)}
    </section>
  );
}
