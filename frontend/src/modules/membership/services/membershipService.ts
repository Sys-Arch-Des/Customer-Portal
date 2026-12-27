import { API } from '../../../shared/config/api';
import { http } from '../../../shared/http/httpClient';

// ISO 4217 currency with an integer amount in minor units.
export interface Money { amount: number; currency: string }

// HTTP-09 `data`. A Standard customer has no start, end or paid amount.
export interface Membership {
  customerId: string;
  membership: 'STANDARD' | 'PREMIUM';
  status: string;
  startsAt: string | null;
  premiumUntil: string | null;
  amountPaid: Money | null;
}

// HTTP-10 `202 Accepted` body. The customer stays Standard until the payment is verified.
export interface Purchase {
  purchaseId: string;
  paymentId: string;
  baseAmount: Money;
  checkoutUrl: string;
  expiresAt: string;
}

// HTTP-29 `data`: the customer's own payment attempt.
export interface Payment {
  paymentId: string;
  businessType: 'MEMBERSHIP' | 'BOOKING';
  status: string;
  baseAmount: Money;
  failureCode: string | null;
  checkoutUrl: string | null;
}

export const membershipService = {
  current: (signal?: AbortSignal) => http.get<Membership>(API.membership.mine, { signal }),
  // The price is CP's own, so only the provider is sent. Asking again returns the checkout that is still open.
  async purchase() {
    const purchase = await http.post<Purchase>(API.membership.purchases, { paymentProvider: 'PAYPAL' });
    if (!/^https:\/\//.test(purchase?.checkoutUrl ?? '')) throw new Error('Invalid checkout response');
    return purchase;
  },
  payment: (paymentId: string, signal?: AbortSignal) => http.get<Payment>(API.payment(paymentId), { signal }),
};