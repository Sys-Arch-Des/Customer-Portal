import { API } from '../../../shared/config/api';
import { http } from '../../../shared/http/httpClient';
import type { BookingStay, Money, OrderCheckout } from './bookingService';

export interface ProviderList {
  items: { provider: string; available: boolean }[];
  unavailableReason: string | null;
}

export interface Payment {
  paymentId: string;
  businessType: string;
  businessId: string;
  provider: string;
  status: string;
  baseAmount?: Money;
  /** What PayPal charges, in USD after a D28 conversion. */
  gatewayAmount: Money;
  /** The rate locked for this attempt: `rate` units of `baseCurrency` per 1 `gatewayCurrency`. */
  fxQuote?: { baseCurrency: string; gatewayCurrency: string; rate: number; source: string;
    fxQuoteId: string | null } | null;
  failureMessage?: string | null;
  checkoutUrl?: string | null;
  expiresAt?: string | null;
  customerReturnStatus?: string | null;
}

export interface Order {
  orderId: string;
  orderStatus: string;
  paymentId: string | null;
  bookingId: string | null;
  reservationStatus: string | null;
  providerName: string | null;
  roomName: string | null;
  checkIn: string;
  checkOut: string;
  quantity: number;
  adults: number;
  children: number;
  cancellationStatus: string | null;
  refusalCode: string | null;
  customerReturnStatus: string | null;
}

export type Stay = Pick<BookingStay, 'providerName' | 'checkIn' | 'checkOut'> &
  Pick<Order, 'orderId' | 'bookingId' | 'orderStatus' | 'reservationStatus'> & {
    group: 'PENDING_AND_ACTIVE' | 'NOT_REVIEWED' | 'PAST';
  };

export const checkoutService = {
  providers(quoteId: string, signal: AbortSignal) {
    const query = new URLSearchParams({ purpose: 'BOOKING', quoteId });
    return http.get<ProviderList>(API.paymentProviders + '?' + query, { signal });
  },
  release(quoteId: string) {
    return http.post<{ holdStatus: string }>(API.bookingQuoteRelease(quoteId));
  },
  async payment(id: string, signal: AbortSignal) {
    const result = await http.get<Payment>(API.payment(id), { signal });
    if (result?.businessType !== 'BOOKING' || result.paymentId !== id || !result.businessId ||
        !result.status || !result.gatewayAmount) throw new Error('Invalid booking payment');
    return result;
  },
  async order(id: string, signal: AbortSignal) {
    const order = await http.get<Order>(API.booking(id), { signal });
    if (order?.orderId !== id || !order.orderStatus) throw new Error('Invalid booking');
    return order;
  },
  async stays(signal: AbortSignal) {
    const items: Stay[] = [];
    const seen = new Set<string>();
    let cursor: string | null = null;
    do {
      const query = new URLSearchParams({ limit: '50' });
      if (cursor) query.set('cursor', cursor);
      const page: { items: Stay[]; nextCursor: string | null } =
        await http.get(API.bookings + '?' + query, { signal });
      items.push(...page.items);
      cursor = page.nextCursor;
      if (cursor && seen.has(cursor)) throw new Error('Repeated bookings cursor');
      if (cursor) seen.add(cursor);
    } while (cursor);
    return items;
  },
  retry(orderId: string, idempotencyKey: string) {
    return http.post<OrderCheckout>(API.booking(orderId) + '/payment-attempts',
      { paymentProvider: 'PAYPAL' }, { idempotencyKey });
  },
  cancel(bookingId: string, idempotencyKey: string) {
    return http.post<{ bookingId: string; cancellationStatus: string }>(
      API.booking(bookingId) + '/cancellation', undefined, { idempotencyKey });
  },
};
