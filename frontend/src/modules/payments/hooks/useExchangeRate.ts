import { useEffect, useState } from 'react';
import { exchangeRate, type ExchangeRate } from '../services/exchangeRateService';

/** CP converts VND only (D28); every other amount needs no rate. */
export const CONVERTED_CURRENCY = 'VND';

/** The display rate, or null while it loads or when it is unavailable. */
export function useExchangeRate(): ExchangeRate | null {
  const [rate, setRate] = useState<ExchangeRate | null>(null);
  useEffect(() => {
    let live = true;
    void exchangeRate(CONVERTED_CURRENCY).then(found => { if (live) setRate(found); });
    return () => { live = false; };
  }, []);
  return rate;
}
