import { API } from '../../../shared/config/api';
import { http } from '../../../shared/http/httpClient';
import { criteriaQuery, type Criteria, type Stay } from '../criteria';

export interface Money { amount: number; currency: string }

export interface Provider {
  providerId: string;
  name: string;
  logoUrl: string | null;
  city: string;
  country: string;
  category: string;
  roomTypes: string[];
  amenities: string[];
  availableQuantity: number;
  minPricePerNight: Money;
  overallRating: number | null;
  ratingCount: number;
}

export interface Room {
  roomId: string;
  name: string;
  roomType: string;
  capacity: number;
  availableQuantity: number;
  pricePerNight: Money;
  images: string[];
  amenities: string[];
}

export interface RoomDetail extends Room {
  providerId: string;
  description: string;
  branchAddress: string;
}

export interface ProviderRooms { provider: Provider; rooms: Room[] }
export interface Results { items: Provider[]; nextCursor: string | null }

export const catalogueService = {
  async search(criteria: Criteria, cursor: string | null, signal: AbortSignal) {
    const params = criteriaQuery(criteria);
    if (cursor) params.set('cursor', cursor);
    const page = await http.get<Results>(API.catalogue.providers + '?' + params, { signal });
    if (!Array.isArray(page?.items)) throw new Error('Invalid search response');
    return page;
  },
  async rooms(id: string, criteria: Criteria, signal: AbortSignal) {
    const result = await http.get<ProviderRooms>(API.catalogue.rooms(id) + '?' + criteriaQuery(criteria), { signal });
    if (!result?.provider || !Array.isArray(result.rooms)) throw new Error('Invalid provider response');
    return result;
  },
  async room(id: string, { checkIn, checkOut }: Stay, signal: AbortSignal) {
    const params = new URLSearchParams({ checkIn, checkOut });
    const result = await http.get<RoomDetail>(API.catalogue.room(id) + '?' + params, { signal });
    if (!result?.roomId) throw new Error('Invalid room response');
    return result;
  },
};
