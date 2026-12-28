// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { App } from '../../App';
import * as avatarCrop from './hooks/avatarCrop';
import { profileService } from './services/profileService';

vi.mock('./hooks/avatarCrop', async original => ({
  ...await original<typeof avatarCrop>(), openPhoto: vi.fn(), cropPhoto: vi.fn(),
}));

const request = vi.fn<typeof fetch>();
const profile = {
  customerId: 'c-1', email: 'an.nguyen@example.com', phone: '+84912345678', countryOfResidence: 'VN',
  birthday: '2000-06-15', displayName: 'An Nguyen' as string | null, passportNumber: null,
  avatarUrl: null as string | null, signInMethod: 'LOCAL',
};
let saved: typeof profile;
let root: Root;
let routes: Record<string, (body: unknown) => Response | Promise<Response>>;

const result = (data: unknown, status = 200) => Response.json({ data }, { status });
const failure = (status: number, code: string, fieldErrors?: { field: string; message: string }[]) =>
  Response.json({ error: { code, message: code, retryable: false, fieldErrors } }, { status });
const sent = (method: string, path: string) => request.mock.calls
  .filter(([url, init]) => (init?.method ?? 'GET') === method && url === path)
  .map(([, init]) => init?.body ? JSON.parse(String(init.body)) as unknown : undefined);
const title = () => document.querySelector('h1')?.textContent;
const text = () => document.querySelector('main')?.textContent ?? '';
const rows = () => [...document.querySelectorAll('dl > div')].map(row => row.textContent);
const input = (id: string) => document.querySelector<HTMLInputElement>('#' + id)!;
const photo = { url: 'blob:photo', width: 400, height: 200 };

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
  saved = { ...profile };
  routes = {
    'POST /api/v1/auth/refresh': () => result({ accessToken: 'jwe',
      accessTokenExpiresAt: new Date(Date.now() + 900_000).toISOString() }),
    'GET /api/v1/customers/me': () => result(saved),
    'GET /api/v1/memberships/me': () => result({ customerId: 'c-1', membership: 'STANDARD', status: 'ACTIVE',
      startsAt: null, premiumUntil: null, amountPaid: null }),
    'PATCH /api/v1/customers/me': body => {
      saved = { ...saved, ...body as object, passportNumber: null };
      return result(saved);
    },
    'POST /api/v1/customers/me/avatar/upload-signature': () => result({ publicId: 'avatar-1' }),
    'PUT /api/v1/customers/me/avatar': () => {
      saved = { ...saved, avatarUrl: 'https://res.cloudinary.com/demo/avatar-1.jpg' };
      return result(saved);
    },
  };
  vi.stubGlobal('fetch', request.mockReset().mockImplementation(async (url, init) => {
    const route = routes[(init?.method ?? 'GET') + ' ' + url];
    if (!route) throw new Error('Unexpected request ' + url);
    return route(init?.body ? JSON.parse(String(init.body)) : undefined);
  }));
  vi.mocked(avatarCrop.openPhoto).mockReset().mockResolvedValue(photo);
  vi.mocked(avatarCrop.cropPhoto).mockReset().mockResolvedValue(new Blob(['square'], { type: 'image/jpeg' }));
  sessionStorage.setItem('cp.refreshToken', 'refresh');
  root = createRoot(document.body.appendChild(document.createElement('div')));
});

afterEach(() => {
  act(() => root.unmount());
  document.body.replaceChildren();
  sessionStorage.clear();
  vi.useRealTimers();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

async function wait() {
  await act(async () => { await vi.advanceTimersByTimeAsync(0); });
}

async function open(path: string) {
  window.history.replaceState(null, '', path);
  await act(async () => root.render(<App />));
  await wait();
}

async function press(copy: string) {
  await act(async () => [...document.querySelectorAll<HTMLElement>('main a, main button')]
    .find(node => node.textContent === copy)!.click());
  await wait();
}

async function fill(id: string, value: string) {
  await act(async () => {
    const field = document.querySelector<HTMLInputElement | HTMLSelectElement>('#' + id)!;
    const prototype = field instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
    Object.getOwnPropertyDescriptor(prototype, 'value')!.set!.call(field, value);
    field.dispatchEvent(new Event(field instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
  });
}

async function choose(file: File) {
  await act(async () => {
    Object.defineProperty(input('photo'), 'files', { configurable: true, value: [file] });
    input('photo').dispatchEvent(new Event('change', { bubbles: true }));
  });
  await wait();
}

const image = (type = 'image/png', name = 'portrait.png') => new File(['image'], name, { type });
const upload = () => vi.spyOn(profileService, 'uploadToCloudinary').mockResolvedValue({
  publicId: 'avatar-1', version: 1, format: 'jpg', signature: 's',
});

it('shows the profile read-only with its three actions', async () => {
  await open('/profile');
  expect(title()).toBe('My profile');
  expect(text()).toContain('Manage your contact details and profile photo.');
  expect(rows()).toEqual(['NameAn Nguyen', 'Emailan.nguyen@example.com', 'Phone+84912345678',
    'Country of residenceVietnam', 'Date of birth15 June 2000']);
  expect(document.querySelector('main input')).toBeNull();
  expect(document.querySelector('.pf-initials')?.textContent).toBe('AN');
  expect(text()).toContain('Your initials are used until you add a profile photo.');
  expect([...document.querySelectorAll('main a')].map(link => [link.textContent, link.getAttribute('href')])).toEqual([
    ['Edit profile', '/profile/edit'], ['Change photo', '/profile/photo'], ['My reviews', '/reviews/me'],
  ]);
});

it('works without a name, and drops the initials once there is a photo', async () => {
  saved = { ...profile, displayName: null };
  await open('/profile');
  expect(rows()[0]).toBe('NameNot added');
  expect(document.querySelector('.pf-initials')?.textContent).toBe('A');
  act(() => root.unmount());

  root = createRoot(document.body.appendChild(document.createElement('div')));
  saved = { ...profile, avatarUrl: 'https://res.cloudinary.com/demo/a.jpg' };
  await open('/profile');
  expect(document.querySelector('.pf-initials')).toBeNull();
  expect(text()).not.toContain('Your initials are used');
});

it('offers another try when the profile does not load', async () => {
  await open('/profile');
  act(() => root.unmount());
  root = createRoot(document.body.appendChild(document.createElement('div')));
  const load = vi.spyOn(profileService, 'get').mockRejectedValueOnce(new Error('offline'));
  await open('/profile');
  expect(document.querySelector('[role="alert"]')?.textContent).toContain('We couldn’t load your profile.');
  load.mockRestore();
  await press('Try again');
  expect(rows()).toHaveLength(5);
});

it('saves the edit form and returns to the profile', async () => {
  await open('/profile');
  await press('Edit profile');
  expect(title()).toBe('Edit profile');
  expect(text()).toContain('Update your personal and contact information.');
  expect([...document.querySelectorAll('main label')].map(label => label.textContent)).toEqual(['Name (optional)',
    'Phone', 'Country of residence', 'Date of birth', 'Passport number (optional)']);
  expect(text()).toContain('Changing your country updates which region is used for your account.');
  expect(text()).not.toMatch(/shard/i);

  await fill('displayName', ' Binh Tran ');
  await fill('countryOfResidence', 'US');
  await press('Save changes');
  expect(title()).toBe('Move your account?');
  expect(rows()).toEqual(['FromVietnam', 'ToUnited States']);
  expect(sent('PATCH', '/api/v1/customers/me')).toHaveLength(0);
  await press('Keep editing');
  expect(input('countryOfResidence').value).toBe('US');
  expect(input('displayName').value).toBe(' Binh Tran ');
  await press('Save changes');
  await press('Confirm move');
  // Without a passport number the saved one is kept, so the field is not sent
  expect(sent('PATCH', '/api/v1/customers/me')).toEqual([{ displayName: 'Binh Tran', phone: '+84912345678',
    countryOfResidence: 'US', birthday: '2000-06-15' }]);
  expect(title()).toBe('My profile');
  expect(document.querySelector('.pf-saved')?.textContent).toBe('Account moved. Your account is now in the United States region.');
  expect((window.history.state as { usr: unknown }).usr).toBeNull(); // so a reload does not say it again
  expect(rows()).toContain('NameBinh Tran');
  expect(rows()).toContain('Country of residenceUnited States');
});

it('lets the customer correct a rejected move without losing the draft', async () => {
  saved = { ...profile, countryOfResidence: 'US' };
  await open('/profile/edit');
  await fill('countryOfResidence', 'VN');
  routes['PATCH /api/v1/customers/me'] = () => failure(503, 'SERVICE_UNAVAILABLE');
  await press('Save changes');
  expect(rows()).toEqual(['FromUnited States', 'ToVietnam']);
  await press('Confirm move');
  expect(title()).toBe('Edit profile');
  expect(input('countryOfResidence').value).toBe('VN');
  expect(document.querySelector('[role="alert"]')?.textContent).toContain('Try again');
  await press('Save changes');
  expect(title()).toBe('Move your account?');
  expect(sent('PATCH', '/api/v1/customers/me')).toHaveLength(1);
});

it('keeps a legacy residence until the customer chooses a supported country', async () => {
  saved = { ...profile, countryOfResidence: 'TH' };
  await open('/profile/edit');
  expect(input('countryOfResidence').value).toBe('TH');
  await fill('displayName', 'An');
  await press('Save changes');
  expect(rows()).toContain('Country of residenceThailand');
  expect(rows()).toContain('NameAn');
  await press('Edit profile');
  await fill('countryOfResidence', 'US');
  await press('Save changes');
  expect(rows()).toEqual(['FromThailand', 'ToUnited States']);
  await press('Confirm change');
  expect(rows()).toContain('Country of residenceUnited States');
  await press('Edit profile');
  expect(document.querySelector('#countryOfResidence option[value="TH"]')).toBeNull();
});

it('keeps the input when a field is wrong, and cancels without saving', async () => {
  await open('/profile/edit');
  await fill('phone', '12');
  await press('Save changes');
  expect(sent('PATCH', '/api/v1/customers/me')).toHaveLength(0);
  expect(document.querySelector('#phone-error')).not.toBeNull();

  routes['PATCH /api/v1/customers/me'] = () => failure(409, 'PHONE_ALREADY_IN_USE',
    [{ field: 'phone', message: 'This phone number is already registered.' }]);
  await fill('phone', '+84900000000');
  await press('Save changes');
  expect(document.querySelector('#phone-error')?.textContent).toBe('This phone number is already registered.');
  expect(input('phone').value).toBe('+84900000000');

  await press('Cancel');
  expect(rows()).toContain('Phone+84912345678');
});

it('hides Cancel while the changes are being saved and shows it again after a failure', async () => {
  // Answers the PATCH only when the test calls it
  let answer!: (response: Response) => void;
  const delayed = () => new Promise<Response>(resolve => { answer = resolve; });
  const cancel = () => [...document.querySelectorAll('main a')].find(link => link.textContent === 'Cancel');
  const release = async (response: Response) => {
    await act(async () => answer(response));
    await wait();
  };
  routes['PATCH /api/v1/customers/me'] = delayed;
 
  await open('/profile/edit');
  await fill('displayName', 'Binh Tran');
  await press('Save changes');
  expect(cancel()).toBeUndefined();
  await release(failure(503, 'SERVICE_UNAVAILABLE'));
  expect(document.querySelector('[role="alert"]')?.textContent).toBe('We couldn’t save your changes. Try again.');
  expect(cancel()).toBeDefined();
  expect(input('displayName').value).toBe('Binh Tran');
 
  await press('Save changes');
  expect(cancel()).toBeUndefined();
  expect(title()).toBe('Edit profile');
  const loads = sent('GET', '/api/v1/customers/me').length;
  saved = { ...saved, displayName: 'Binh Tran' };
  await release(result(saved));
  expect(title()).toBe('My profile');
  expect(sent('GET', '/api/v1/customers/me')).toHaveLength(loads + 1);
  expect(rows()).toContain('NameBinh Tran');
});

it('previews a square crop and uploads only after Save photo', async () => {
  const uploaded = upload();
  await open('/profile/photo');
  expect(title()).toBe('Change profile photo');
  expect(text()).toContain('Choose a square crop before saving.');
  expect(text()).toContain('Current profile photo preview');
  expect(text()).toContain('Use a supported image file of up to 5 MB. We save a 256 × 256 px profile photo.');
  await press('Save photo');
  expect(document.querySelector('[role="alert"]')?.textContent).toBe('Choose an image first.');

  await choose(image());
  const preview = document.querySelector<HTMLImageElement>('.pf-square img')!;
  expect(preview.style.width).toBe('200%');
  expect(preview.style.left).toBe('-50%');
  await act(async () => document.querySelector('.pf-square')!
    .dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowRight', bubbles: true })));
  expect(preview.style.left).toBe('-45%');
  expect(uploaded).not.toHaveBeenCalled();

  await press('Save photo');
  expect(vi.mocked(avatarCrop.cropPhoto).mock.calls[0][1].x).toBeCloseTo(0.45);
  expect(uploaded.mock.calls[0][1].type).toBe('image/jpeg');
  expect(title()).toBe('My profile');
  expect(document.querySelector('.pf-avatar img')?.getAttribute('src')).toContain('avatar-1.jpg');
});

it('leaves the old photo when the customer cancels', async () => {
  const uploaded = upload();
  await open('/profile/photo');
  await choose(image());
  await press('Cancel');
  expect(title()).toBe('My profile');
  expect(uploaded).not.toHaveBeenCalled();
  expect(sent('PUT', '/api/v1/customers/me/avatar')).toHaveLength(0);
});

it('rejects a PDF and an unreadable image, then accepts another file', async () => {
  await open('/profile/photo');
  await choose(image('application/pdf', 'portrait.pdf'));
  const error = 'Choose a supported image under 5 MB. PDF files are not supported.';
  expect(text()).toContain('Choose a different file and try again.');
  expect(text()).toContain('portrait.pdf');
  expect(document.querySelector('#photo-error')?.textContent).toBe(error);
  expect([...document.querySelectorAll('.bk-actions > *')].map(node => node.textContent))
    .toEqual(['Choose another image', 'Cancel']);

  vi.mocked(avatarCrop.openPhoto).mockRejectedValueOnce(new Error('not an image'));
  await choose(image());
  expect(document.querySelector('#photo-error')?.textContent).toBe(error);

  await choose(image());
  expect(document.querySelector('#photo-error')).toBeNull();
  expect(document.querySelector('.pf-square')).not.toBeNull();
});

it('keeps the crop when the upload fails', async () => {
  upload().mockRejectedValueOnce(new Error('offline'));
  await open('/profile/photo');
  await choose(image());
  await press('Save photo');
  expect(document.querySelector('[role="alert"]')?.textContent).toBe('We couldn’t save your photo. Try again.');
  expect(document.querySelector('.pf-square')).not.toBeNull();
  await press('Save photo');
  expect(title()).toBe('My profile');
});
