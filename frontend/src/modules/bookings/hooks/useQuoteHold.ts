import { useCallback, useEffect, useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { bookingService, type Quote } from '../services/bookingService';

/** Browser navigation to the payment provider. Kept separate so tests can observe it. */
export const checkoutRedirect = {
  open(url: string) {
    window.location.assign(url);
  },
};

const KEY_PREFIX = 'rs.checkout-key.';

/** One Idempotency-Key per quote, kept for the tab so a reload or retry resumes the same order (HTTP-19). */
function checkoutKey(quoteId: string) {
  const stored = sessionStorage.getItem(KEY_PREFIX + quoteId);
  if (stored) return stored;
  const key = 'checkout-' + crypto.randomUUID();
  sessionStorage.setItem(KEY_PREFIX + quoteId, key);
  return key;
}

function isOver(quote: Quote) {
  return quote.holdStatus !== 'HELD' || Date.parse(quote.expiresAt) <= Date.now();
}

/** Watches the hold expiry and starts the PayPal checkout for a held quote. */
export function useQuoteHold(quote: Quote | null) {
  const [expired, setExpired] = useState(() => (quote ? isOver(quote) : false));
  const [problem, setProblem] = useState<string | null>(null);
  const [starting, setStarting] = useState(false);

  useEffect(() => {
    if (!quote || expired) return;
    const left = Date.parse(quote.expiresAt) - Date.now();
    const timer = setTimeout(() => setExpired(true), Math.max(0, left));
    return () => clearTimeout(timer);
  }, [quote, expired]);

  const checkout = useCallback(async () => {
    if (!quote || starting || expired) return;
    setStarting(true);
    setProblem(null);
    try {
      const order = await bookingService.createOrder(quote, checkoutKey(quote.quoteId));
      checkoutRedirect.open(order.checkoutUrl);
    } catch (cause) {
      if (cause instanceof HttpError && cause.error.code === 'QUOTE_EXPIRED') {
        setExpired(true);
      } else if (cause instanceof HttpError && cause.error.code === 'QUOTE_ALREADY_ORDERED') {
        setProblem('Checkout has already started for this quote.');
      } else if (cause instanceof HttpError && cause.status === 503) {
        setProblem('Checkout is temporarily unavailable. Your room is still held; try again in a moment.');
      } else if (cause instanceof HttpError) {
        setProblem(cause.error.message || 'Checkout couldn’t be started.');
      } else {
        setProblem('We couldn’t reach RoomScanner. Check your connection and try again.');
      }
    } finally {
      setStarting(false);
    }
  }, [expired, quote, starting]);

  return { expired, problem, starting, checkout };
}
