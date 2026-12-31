import { API } from '../../../shared/config/api';
import { http } from '../../../shared/http/httpClient';

/** `rate` units of `currency` for 1 `baseCurrency` (USD). An estimate for display only. */
export interface ExchangeRate {
  baseCurrency: string;
  currency: string;
  rate: number;
  source: 'PAYPAL' | 'VIETCOMBANK' | 'FIXED';
  expiresAt: string | null;
}

const TTL_MS = 60_000;
const cache = new Map<string, { at: number; rate: Promise<ExchangeRate | null> }>();

/** One shared read per currency and minute; a failed read is forgotten so the next screen asks again. */
export function exchangeRate(currency: string, now = Date.now()): Promise<ExchangeRate | null> {
  const cached = cache.get(currency);
  if (cached && now - cached.at < TTL_MS) return cached.rate;
  const rate = http.get<ExchangeRate>(API.exchangeRates + '?' + new URLSearchParams({ currency }))
    .then(found => found && found.rate > 0 && found.currency === currency ? found : null)
    .catch(() => null)
    .then(found => {
      if (!found) cache.delete(currency);
      return found;
    });
  cache.set(currency, { at: now, rate });
  return rate;
}

export function forgetExchangeRates() {
  cache.clear();
}
