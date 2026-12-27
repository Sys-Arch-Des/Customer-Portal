import { useState, type FormEvent } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTextField } from '../../../headless/text-field/useTextField';
import { criteriaQuery, readCriteria, searchError, type Criteria } from '../criteria';

/** `submitted` is true when the URL already carries a search, so a stale link explains why no results appear. */
export function useSearchForm(initial: Criteria, submitted = false) {
  const [, setParams] = useSearchParams();
  const [error, setError] = useState(() => (submitted ? searchError(initial) : ''));
  const [city, setCity] = useState(initial.city);
  const [keyword, setKeyword] = useState(initial.q);
  const destination = useTextField({ name: 'city', required: true, value: city, onValueChange: setCity });
  const query = useTextField({ name: 'q', value: keyword, onValueChange: setKeyword });

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const params = new URLSearchParams();
    new FormData(event.currentTarget).forEach((value, name) => params.append(name, String(value)));
    const criteria = readCriteria(params);
    const message = searchError(criteria);
    setError(message);
    if (!message) setParams(criteriaQuery(criteria));
  }

  return { destination, query, error, submit };
}
