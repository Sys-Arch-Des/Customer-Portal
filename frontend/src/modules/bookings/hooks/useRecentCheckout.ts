import { useEffect, useState } from 'react';
import { useSession } from '../../../state/session/useSession';
import { checkoutService, type Stay } from '../services/checkoutService';

// HTTP-20 deliberately excludes unpaid orders. Keep only a pointer to this tab's
// latest checkout, never the PayPal URL or a client-side payment decision.
export function rememberCheckout(customer: string | undefined, paymentId: string, source: 'created' | 'return') {
  if (!customer || !paymentId) return;
  try {
    const key = 'rs.last-checkout.' + customer;
    // Browser history can reopen an older attempt after a successful retry.
    if (source === 'return' && sessionStorage.getItem(key)) return;
    sessionStorage.setItem(key, paymentId);
  } catch {
    // A storage restriction must not interrupt the PayPal redirect.
  }
}

export function useRecentCheckout(stays: Stay[] | undefined) {
  const customer = useSession().user?.id;
  const [recent, setRecent] = useState<{ customer: string; paymentId: string }>();

  useEffect(() => {
    setRecent(undefined);
    if (!customer || !stays) return;
    const request = new AbortController();
    const { signal } = request;
    let timer: ReturnType<typeof setTimeout> | undefined;
    async function check(owner: string) {
      const paymentId = sessionStorage.getItem('rs.last-checkout.' + owner);
      if (!paymentId) return;
      const payment = await checkoutService.payment(paymentId, signal);
      if (signal.aborted || payment.provider !== 'PAYPAL' ||
          !['FAILED', 'EXPIRED', 'PAYER_ACTION_REQUIRED'].includes(payment.status)) return;
      const order = await checkoutService.order(payment.businessId, signal);
      const left = Date.parse(payment.expiresAt ?? '') - Date.now();
      if (signal.aborted || order.orderStatus !== 'PAYMENT_PENDING' || !(left > 0)) return;
      setRecent({ customer: owner, paymentId });
      timer = setTimeout(() => setRecent(undefined), left);
    }
    // Recovery is optional. An unavailable payment must not hide the stay list.
    void check(customer).catch(() => {});
    return () => { request.abort(); clearTimeout(timer); };
  }, [customer, stays]);

  return recent?.customer === customer ? recent?.paymentId : undefined;
}
