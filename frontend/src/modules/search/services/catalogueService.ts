import { API } from '../../../shared/config/api';
import { http } from '../../../shared/http/httpClient';
import { criteriaQuery, type Criteria } from '../criteria';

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
interface Ref { platformId: string; entityId: string }

export interface PartnerRoom {
  room: Ref;
  provider: Ref;
  branch: Ref;
  providerName: string;
  roomName: string;
  roomType: string;
  cityName: string;
  country: string;
  propertyTimeZone: string;
  capacity: number;
  availableQuantity: number;
  priceHintPerNight: Money | null;
  images: string[];
  amenities: string[];
  description?: string;
  address?: { line: string; district?: string };
  sizeSqm?: number;
  checkInTime?: string;
  checkOutTime?: string;
  bookingRules?: {
    minNights?: number; maxNights?: number; minLeadTimeHours?: number;
    maxLeadTimeDays?: number; maxQuantity?: number;
  };
}

export interface Results {
  items: Provider[];
  nextCursor: string | null;
  partnerRooms?: PartnerRoom[];
  partnerNextCursor?: string | null;
  partnersUnavailable?: boolean;
}

export const catalogueService = {
  async search(criteria: Criteria, cursor: string | null, partnerCursor: string | null, signal: AbortSignal) {
    const params = criteriaQuery(criteria);
    if (cursor) params.set('cursor', cursor);
    if (partnerCursor) params.set('partnerCursor', partnerCursor);
    const page = await http.get<Results>(API.catalogue.providers + '?' + params, { signal });
    if (!Array.isArray(page?.items)) throw new Error('Invalid search response');
    return page;
  },
  async rooms(id: string, criteria: Criteria, signal: AbortSignal) {
    const result = await http.get<ProviderRooms>(API.catalogue.rooms(id) + '?' + criteriaQuery(criteria), { signal });
    if (!result?.provider || !Array.isArray(result.rooms)) throw new Error('Invalid provider response');
    return result;
  },
  async partnerRoom(id: string, platformId: string, criteria: Criteria, signal: AbortSignal) {
    const { checkIn, checkOut, adults, children, rooms } = criteria;
    const params = new URLSearchParams({ platformId, checkIn, checkOut,
      adults: String(adults), children: String(children), rooms: String(rooms) });
    const room = await http.get<PartnerRoom>(API.catalogue.room(id) + '?' + params, { signal });
    if (room?.room?.platformId !== platformId || room.room.entityId !== id) throw new Error('Invalid partner room');
    return room;
  },
  async room(id: string, { checkIn, checkOut }: Criteria, signal: AbortSignal) {
    const params = new URLSearchParams({ checkIn, checkOut });
    const result = await http.get<RoomDetail>(API.catalogue.room(id) + '?' + params, { signal });
    if (!result?.roomId) throw new Error('Invalid room response');
    return result;
  },
};
