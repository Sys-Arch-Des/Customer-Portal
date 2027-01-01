import { useSession } from '../../../state/session/useSession';
import { rememberCheckout } from './useRecentCheckout';
import { useNavigate } from 'react-router-dom';
import { useCallback, useEffect, useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { bookingService, type Quote } from '../services/bookingService';
import { checkoutService, type ProviderList } from '../services/checkoutService';

export function openPayPal(url: string) {
  const target = new URL(url);
  if (!['https://www.paypal.com', 'https://www.sandbox.paypal.com'].includes(target.origin)
      || target.username || target.password) throw new Error('Invalid PayPal destination');
  checkoutRedirect.open(url);
}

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
  const customer = useSession().user?.id;
  const navigate = useNavigate();
  const [expired, setExpired] = useState(() => (quote ? isOver(quote) : false));
  const [problem, setProblem] = useState<string | null>(null);
  const [starting, setStarting] = useState(false);
  const [providers, setProviders] = useState<ProviderList>();
  const [released, setReleased] = useState(false);
  const [hasOrder, setHasOrder] = useState(quote?.holdStatus === 'CONVERTED');
  const [choosing, setChoosing] = useState(false);
  const paypal = providers?.items.some(item => item.provider === 'PAYPAL' && item.available);

  useEffect(() => {
    if (!choosing || !quote || expired) return;
    const request = new AbortController();
    setProblem(null);
    checkoutService.providers(quote.quoteId, request.signal).then(result => {
      if (!Array.isArray(result?.items)) throw new Error();
      if (!request.signal.aborted) setProviders(result);
    }).catch(cause => {
      if (request.signal.aborted) return;
      setChoosing(false);
      if (cause instanceof HttpError && cause.error.code === 'QUOTE_EXPIRED') setExpired(true);
      else setProblem('We couldn’t load payment options. Try again.');
    });
    return () => request.abort();
  }, [choosing, quote, expired]);

  async function release() {
    if (!quote || starting || expired) return;
    setStarting(true);
    setProblem(null);
    try {
      const result = await checkoutService.release(quote.quoteId);
      if (result.holdStatus === 'EXPIRED') setExpired(true);
      else if (['RELEASE_REQUESTED', 'RELEASED'].includes(result.holdStatus)) setReleased(true);
      else if (result.holdStatus === 'CONVERTED') setHasOrder(true);
      else setProblem('We couldn’t confirm the release. Try again.');
    } catch (cause) {
      if (cause instanceof HttpError && cause.status === 409 && cause.error.code === 'ORDER_IN_PROGRESS') {
        setHasOrder(true);
      } else {
        setProblem('We couldn’t confirm the release. Check your connection and try again.');
      }
    } finally {
      setStarting(false);
    }
  }

  useEffect(() => {
    if (!quote || expired) return;
    const left = Date.parse(quote.expiresAt) - Date.now();
    const timer = setTimeout(() => setExpired(true), Math.max(0, left));
    return () => clearTimeout(timer);
  }, [quote, expired]);

  const checkout = useCallback(async () => {
    if (!quote || starting || expired || !paypal || isOver(quote)) return;
    setStarting(true);
    setProblem(null);
    try {
      const order = await bookingService.createOrder(quote, checkoutKey(quote.quoteId));
      rememberCheckout(customer, order.cpPaymentId, 'created');
      if (quote.totalAmount.currency === 'USD') openPayPal(order.checkoutUrl);
      else {
        if (!order.cpPaymentId) throw new Error('Missing payment ID');
        navigate('/payments/' + encodeURIComponent(order.cpPaymentId), { replace: true, state: { reviewFx: true } });
      }
    } catch (cause) {
      if (cause instanceof HttpError && cause.error.code === 'QUOTE_EXPIRED') {
        setExpired(true);
      } else if (cause instanceof HttpError && cause.error.code === 'QUOTE_ALREADY_ORDERED') {
        setHasOrder(true);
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
  }, [customer, expired, quote, starting, paypal, navigate]);

  return { expired, problem, starting, checkout, providers, paypal, hasOrder, released, release,
    choose: () => setChoosing(true), choosing };
}
