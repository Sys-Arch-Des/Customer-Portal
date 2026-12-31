// Test the production bundle in an installed Chromium browser. No gateway or partner traffic.
import assert from 'node:assert/strict';
import { chromium } from 'playwright-core';
import { preview } from 'vite';

const dates = { checkIn: '2027-01-18', checkOut: '2027-01-20' };
const query = '?' + new URLSearchParams({ ...dates, country: 'VN', city: 'dalat', adults: '2' });
const provider = {
  providerId: 'p1', name: 'Pine House Đà Lạt', city: 'dalat', country: 'VN', category: 'HOTEL',
  overallRating: 4.8, amenities: ['FREE_WIFI'], minPricePerNight: { amount: 2250, currency: 'USD' },
};
const room = {
  roomId: 'r1', providerId: 'p1', name: 'Double room', roomType: 'DOUBLE_BED', capacity: 2,
  availableQuantity: 2, pricePerNight: provider.minPricePerNight, images: [], amenities: ['KITCHEN'],
};
const stay = {
  ...dates, providerId: 'p1', providerName: provider.name, platformId: 'platform-14', roomName: room.name,
  orderId: 'o1', bookingId: 'b1', paymentId: 'pay1', adults: 2, children: 0, quantity: 1,
  orderStatus: 'BOOKING_ACCEPTED', reservationStatus: 'APPROVED', group: 'PENDING_AND_ACTIVE',
};
const review = {
  reviewId: 'rev1', providerId: 'p1', providerName: provider.name, customerName: 'An Nguyen',
  overall: 4, categoryRatings: [], comment: 'A relaxing stay.', createdAt: '2026-12-01',
};
const total = { amount: 4500, currency: 'USD' };
const expiresAt = '2027-01-10T01:10:00Z';
const customerId = 'c1';
const event = {
  eventId: 'e1', name: 'Da Lat Flower Festival', description: 'Flower displays in the city centre.',
  city: 'dalat', cityName: 'Da Lat', province: 'Lam Dong', country: 'VN', venue: 'Flower Park',
  startDate: '2027-01-18', endDate: '2027-01-20',
};
const favourite = { ...event, isFavourite: true };
const responses = {
  notifications: { items: [{ notificationId: 'n1', type: 'BOOKING_CONFIRMED', sourceType: 'BOOKING',
    sourceId: stay.bookingId, title: 'Booking confirmed', message: 'Your stay is confirmed.',
    isRead: false, createdAt: '2027-01-09T12:00:00Z' }], nextCursor: null },
  'payments/exchange-rates': { baseCurrency: 'USD', currency: 'VND', rate: 25400, source: 'FIXED', expiresAt: null },
  events: { items: [favourite] },
  'events/e1': favourite,
  'admin/events': { items: [{ ...event, endsAt: '2027-01-20T17:00:00Z', favouriteCount: 1 }] },
  'admin/events/cities': { items: [{ code: event.city, name: event.cityName, country: event.country }] },
  'auth/refresh': { accessToken: 'fixture', accessTokenExpiresAt: expiresAt },
  'customers/me': { customerId, email: 'an@example.com', phone: '+84901234567',
    birthday: '1998-01-01', countryOfResidence: 'VN' },
  'memberships/me': { customerId, membership: 'STANDARD', status: 'ACTIVE',
    startsAt: null, premiumUntil: null, amountPaid: null },
  providers: { items: [provider], nextCursor: null },
  'providers/p1/rooms': { provider, rooms: [room] },
  'rooms/r1': room,
  'providers/p1/reviews': { items: [review], nextCursor: null },
  'reviews/me': { items: [review], nextCursor: null },
  'review-options': { category: 'ROOM', starGroup: '4-5', options: [{ optionId: 'quiet', label: 'Quiet room' }] },
  bookings: { items: [stay, { ...stay, orderId: 'o2', bookingId: 'b2', group: 'NOT_REVIEWED',
    checkIn: '2026-12-01', checkOut: '2026-12-03', reservationStatus: 'COMPLETED',
    reviewEligibilityStatus: 'ELIGIBLE', reviewEligibleFrom: '2026-12-03T11:00:00Z' }], nextCursor: null },
  'bookings/o1': stay,
  'payments/pay1': { paymentId: 'pay1', businessType: 'BOOKING', businessId: 'o1',
    provider: 'PAYPAL', status: 'SUCCEEDED', gatewayAmount: total },
  'booking-quotes': { ...dates, quoteId: 'q1', quoteRequestId: 'qr1', providerId: 'p1', roomId: 'r1',
    quantity: 1, adults: 2, children: 0, membership: 'STANDARD', subtotalAmount: total,
    discountAmount: { amount: 0, currency: 'USD' }, totalAmount: total, expiresAt, holdStatus: 'HELD' },
  'payments/providers': { items: [{ provider: 'PAYPAL', available: true }] },
};

const browser = await chromium.launch({ channel: process.env.BROWSER_CHANNEL ??
  (process.platform === 'win32' ? 'msedge' : 'chrome') });
const server = await preview({ preview: { host: '127.0.0.1', port: 0 } });
const failures = [];
try {
  const page = await browser.newPage({ baseURL: server.resolvedUrls.local[0] });
  page.setDefaultTimeout(4500);
  await page.clock.setFixedTime(new Date('2027-01-10T01:00:00Z'));
  page.on('pageerror', error => failures.push(error.message));
  await page.routeWebSocket('**/ws**', () => {});
  await page.route('**/api/v1/**', route => {
    const key = new URL(route.request().url()).pathname.slice('/api/v1/'.length);
    if (!Object.hasOwn(responses, key)) failures.push('Unexpected request ' + key);
    return route.fulfill({ json: { data: responses[key] } });
  });

  async function check(name, selector = 'h1') {
    await page.locator(selector).first().waitFor({ state: 'visible' });
    for (const width of [320, 390, 581, 768, 1120, 1440]) {
      await page.setViewportSize({ width, height: 844 });
      const errors = await page.evaluate(async () => {
        await document.fonts.ready;
        const problems = [];
        if (document.documentElement.scrollWidth > innerWidth) problems.push('page overflow');
        for (const el of document.querySelectorAll('a,button,input,select,textarea,dialog')) {
          const box = el.getBoundingClientRect();
          if (!box.width || !box.height) continue;
          if (box.left < -1 || box.right > innerWidth + 1) problems.push(el.outerHTML.slice(0, 65));
        }
        const groups = [...document.querySelectorAll('.bk-groups button')];
        if (new Set(groups.map(el => el.offsetTop)).size > 1) problems.push('split booking tabs');
        for (const el of document.querySelectorAll('.stay-header nav a, .home-page a, .profile__save')) {
          if (el.getBoundingClientRect().height < 44) problems.push('small target ' + el.textContent);
        }
        if (innerWidth <= 580) {
          for (const link of document.querySelectorAll('.stay-header nav a')) {
            if (link.scrollWidth > link.clientWidth) problems.push('overflowing tab ' + link.textContent);
          }
          for (const star of document.querySelectorAll('.review-category [role=radio]')) {
            if (star.offsetWidth < 44 || star.offsetHeight < 44) problems.push('small rating target');
          }
        }
        return problems;
      });
      if (errors.length) failures.push({ name, width, errors });
      if (process.env.SHOTS && [320, 390, 1120].includes(width)) {
        await page.evaluate(() => window.scrollTo(0, 0));
        await page.screenshot({ path: process.env.SHOTS + '/' + name + '-' + width + '.png' });
      }
    }
    console.log('Checked', name);
  }

  for (const url of ['/register', '/login', '/activate', '/auth/google/callback', '/missing']) {
    await page.goto(url);
    await check(url.split('/').pop());
  }
  await page.goto('/');
  await check('guest-home', 'a[href="/login"]');
  await page.addInitScript(() => sessionStorage.setItem('cp.refreshToken', 'fixture'));
  for (const [name, url, selector] of [
    ['home', '/', 'a[href="/profile"]'], ['logout', '/logout', '.auth-form'],
    ['profile', '/profile', '.profile__save'], ['search', '/search' + query, '.stay-card .money-converted'],
    ['notifications', '/notifications', '.nt-list button'],
    ['rooms', '/providers/p1/rooms' + query, '.stay-room'], ['detail', '/rooms/r1' + query, '.stay-gallery'],
    ['public', '/providers/p1/reviews', '.review-card'], ['order', '/bookings/o1', '.bk-details'],
    ['payment', '/payments/pay1', '.bk-details'], ['bookings', '/bookings', '.bk-stay'],
  ]) {
    await page.goto(url);
    await check(name, selector);
    if (name === 'profile') {
      await page.locator('.profile__header a').focus();
      await page.keyboard.press('Tab');
      assert.equal(await page.locator('input[type=file]').evaluate(el => el === document.activeElement), true);
      assert.equal(await page.locator('#passportNumber').getAttribute('aria-describedby'), 'passport-hint');
      await page.locator('#passport-hint').waitFor();
      await page.locator('#passportNumber').fill('invalid!');
      await page.locator('.profile__save').click();
      await page.locator('#passportNumber-error').waitFor();
      assert.equal(await page.locator('#passportNumber').getAttribute('aria-describedby'),
        'passportNumber-error passport-hint');
    }
  }
  await page.getByRole('button', { name: /Not Reviewed/ }).click();
  await check('completed', '.bk-stay');
  await page.getByRole('button', { name: /Past/ }).click();
  await check('past', '.bk-notice');
  await page.goto('/reviews/me');
  await check('reviews', '.review-card');
  await page.locator('.review-card__archive').click();
  await check('archive', 'dialog[open]');
  await page.keyboard.press('Escape');
  await page.getByText('Edit review').click();
  await check('edit', '#review-comment');
  await page.goto('/reviews/new');
  await check('picker', '.review-card');
  await page.locator('.review-card button').click();
  await page.setViewportSize({ width: 320, height: 640 });
  const star = page.getByRole('radiogroup', { name: 'Room comfort' }).locator('button').last();
  await page.evaluate(() => document.fonts.ready);
  await star.scrollIntoViewIfNeeded();
  const before = await star.evaluate(el => el.getBoundingClientRect().top + scrollY);
  await star.click();
  assert.equal(await star.evaluate(el => el.getBoundingClientRect().top + scrollY), before);
  await page.mouse.move(0, 0);
  await check('write', '.review-presets button');
  await page.goto('/rooms/r1/book' + query);
  await check('guests', '.bk-form');
  await page.locator('.bk-form button[type=submit]').click();
  await check('quote', '.bk-notice .bk-button--primary');
  await page.getByText('Continue to checkout').click();
  await check('checkout', '.bk-options');
  await page.setViewportSize({ width: 390, height: 640 });
  const pay = page.getByRole('button', { name: 'Continue to PayPal' });
  await pay.scrollIntoViewIfNeeded();
  await pay.click({ trial: true });

  await page.goto('/membership');
  await check('membership-offer', 'a[href="/membership/buy"]');
  await page.getByRole('link', { name: 'Get Premium' }).click();
  await check('membership-buy', '.premium-option');

  // Reload with an active HTTP-09 response to measure the wider signed-in header.
  responses['memberships/me'] = { customerId, membership: 'PREMIUM', status: 'ACTIVE',
    startsAt: '2027-01-01T00:00:00Z', premiumUntil: '2028-01-01T00:00:00Z',
    amountPaid: { amount: 10000, currency: 'USD' } };
  await page.goto('/membership');
  await page.locator('.stay-premium').waitFor({ state: 'visible' });
  await check('membership-active', '.bk-details');
  for (const [name, url, selector] of [
    ['events', '/events', '.ev-list a[href="/events/e1"]'],
    ['favourites', '/events/favourites', '.ev-list a[href="/events/e1"]'],
    ['event-detail', '/events/e1', '.ev-description'],
    ['admin-events', '/admin/events', '.ev-list a[href="/admin/events/e1/edit"]'],
    ['event-create', '/admin/events/new', '.ev-form'],
    ['event-edit', '/admin/events/e1/edit', '.ev-form'],
  ]) {
    await page.goto(url);
    await check(name, selector);
  }
  assert.deepEqual(failures, []);
} finally {
  await browser.close();
  await server.close();
}
