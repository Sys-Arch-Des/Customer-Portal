import { useExchangeRate } from '../hooks/useExchangeRate';
import type { ExchangeRate } from '../services/exchangeRateService';

export interface Money { amount: number; currency: string }

function digits(currency: string) {
  return new Intl.NumberFormat('en-GB', { style: 'currency', currency }).resolvedOptions().maximumFractionDigits ?? 2;
}

/** "1,143,000 VND" and "US$45.00", as in the Figma payment frames. */
export function formatMoney({ amount, currency }: Money, sign = '') {
  if (currency === 'VND') return sign + new Intl.NumberFormat('en-US').format(amount) + ' VND';
  const format = new Intl.NumberFormat('en-GB', { style: 'currency', currency });
  return sign + format.format(amount / 10 ** digits(currency));
}

/**
 * The same amount in the other currency: VND → USD rounded up to the cent, as Payment charges it, and USD → VND
 * rounded to the dong. Null when there is no rate or the currency is neither.
 */
export function convert(value: Money, rate: ExchangeRate | null): Money | null {
  if (!rate || !Number.isFinite(value.amount)) return null;
  const base = rate.baseCurrency;
  if (value.currency === rate.currency) {
    const cents = 10 ** digits(base);
    return { amount: Math.ceil(value.amount / 10 ** digits(rate.currency) / rate.rate * cents - 1e-9), currency: base };
  }
  if (value.currency === base) {
    return { amount: Math.round(value.amount / 10 ** digits(base) * rate.rate * 10 ** digits(rate.currency)),
      currency: rate.currency };
  }
  return null;
}

/** "≈ US$45.00" under a VND price, "≈ 1,320,800 VND" under a USD one; nothing without a rate. */
export function Converted({ value, suffix = '' }: { value: Money; suffix?: string }) {
  const other = convert(value, useExchangeRate());
  return other ? <span className="money-converted">≈ {formatMoney(other)}{suffix}</span> : null;
}

const SOURCES: Record<string, string> = { PAYPAL: 'PayPal rate', VIETCOMBANK: 'Vietcombank transfer rate' };

/** "1 USD = 25,770 VND, Vietcombank transfer rate"; the fixed fallback names no source. */
export function rateText(rate: { rate: number; baseCurrency?: string; currency?: string; source?: string },
  base = 'USD', quote = 'VND') {
  const source = rate.source ? SOURCES[rate.source] : undefined;
  return '1 ' + (rate.baseCurrency ?? base) + ' = ' + new Intl.NumberFormat('en-US', { maximumFractionDigits: 2 })
    .format(rate.rate) + ' ' + (rate.currency ?? quote) + (source ? ', ' + source : '');
}
