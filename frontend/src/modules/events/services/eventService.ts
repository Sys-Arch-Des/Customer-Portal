import { API } from '../../../shared/config/api';
import { http } from '../../../shared/http/httpClient';

// Dates are local dates in the city of the event, and both days are included.
interface EventDetails {
  eventId: string;
  name: string;
  description: string;
  city: string; // PP's city code, for example hcmc
  cityName: string;
  province: string | null;
  country: string;
  venue: string;
  startDate: string;
  endDate: string;
}

// HTTP-11 `data`: an event as a Premium customer sees it.
export interface RegionalEvent extends EventDetails {
  isFavourite: boolean;
}

// HTTP-12 `data`: an event as an admin sees it.
export interface AdminEvent extends EventDetails {
  endsAt: string;
  favouriteCount: number;
}

export interface EventCity { code: string; name: string; country: string }

// HTTP-12 body. The server takes the country and the time zone from the city.
export interface EventInput {
  name: string;
  description: string;
  city: string;
  province: string;
  venue: string;
  startDate: string;
  endDate: string;
}

const items = <T>(page: { items: T[] }) => page.items;

export const eventService = {
  list: (signal?: AbortSignal) => http.get<{ items: RegionalEvent[] }>(API.events, { signal }).then(items),
  get: (eventId: string, signal?: AbortSignal) => http.get<RegionalEvent>(API.event(eventId), { signal }),
  // HTTP-13. Saving an event twice keeps one favourite.
  save: (eventId: string) => http.post<void>(API.eventFavourite(eventId)),
  remove: (eventId: string) => http.delete<void>(API.eventFavourite(eventId)),
};

export const adminEventService = {
  list: (signal?: AbortSignal) => http.get<{ items: AdminEvent[] }>(API.adminEvents, { signal }).then(items),
  cities: (signal?: AbortSignal) => http.get<{ items: EventCity[] }>(API.adminEventCities, { signal }).then(items),
  create: (input: EventInput) => http.post<AdminEvent>(API.adminEvents, input),
  update: (eventId: string, changes: Partial<EventInput>) =>
    http.patch<AdminEvent>(API.adminEvent(eventId), changes),
  delete: (eventId: string) => http.delete<void>(API.adminEvent(eventId)),
};
