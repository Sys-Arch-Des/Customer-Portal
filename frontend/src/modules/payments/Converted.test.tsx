import { afterEach, expect, it, vi } from 'vitest';
import { convert, formatMoney, rateText } from './ui/Converted';
import { exchangeRate, forgetExchangeRates } from './services/exchangeRateService';

const rate = { baseCurrency: 'USD', currency: 'VND', rate: 25400, source: 'FIXED' as const, expiresAt: null };

afterEach(() => {
  forgetExchangeRates();
  vi.unstubAllGlobals();
});

it('writes VND and USD as in the Figma payment frames', () => {
  expect(formatMoney({ amount: 1_143_000, currency: 'VND' })).toBe('1,143,000 VND');
  expect(formatMoney({ amount: 4500, currency: 'USD' })).toBe('US$45.00');
  expect(formatMoney({ amount: 500, currency: 'USD' }, '−')).toBe('−US$5.00');
  expect(rateText(rate)).toBe('1 USD = 25,400 VND');
  expect(rateText({ ...rate, rate: 25770, source: 'VIETCOMBANK' })).toBe('1 USD = 25,770 VND, Vietcombank transfer rate');
  expect(rateText({ ...rate, rate: 25500.5, source: 'PAYPAL' })).toBe('1 USD = 25,500.5 VND, PayPal rate');
});

it('estimates VND in USD rounded up to the cent, as Payment charges it, and USD in whole dong', () => {
  expect(convert({ amount: 1_143_000, currency: 'VND' }, rate)).toEqual({ amount: 4500, currency: 'USD' });
  expect(convert({ amount: 1_000_000, currency: 'VND' }, rate)).toEqual({ amount: 3938, currency: 'USD' });
  expect(convert({ amount: 5200, currency: 'USD' }, rate)).toEqual({ amount: 1_320_800, currency: 'VND' });
  expect(convert({ amount: 4500, currency: 'EUR' }, rate)).toBeNull();
  expect(convert({ amount: 4500, currency: 'USD' }, null)).toBeNull();
});

it('reads the display rate once per currency and asks again after a failure', async () => {
  const request = vi.fn<typeof fetch>()
    .mockResolvedValueOnce(Response.json({ error: { code: 'SERVICE_UNAVAILABLE', message: 'x', retryable: true } },
      { status: 503 }))
    .mockResolvedValueOnce(Response.json({ data: rate }));
  vi.stubGlobal('fetch', request);

  expect(await exchangeRate('VND', 0)).toBeNull();
  expect(await exchangeRate('VND', 1)).toEqual(rate);
  expect(await exchangeRate('VND', 2)).toEqual(rate);
  expect(request).toHaveBeenCalledTimes(2);
  expect(String(request.mock.calls[1][0])).toContain('/api/v1/payments/exchange-rates?currency=VND');
});
