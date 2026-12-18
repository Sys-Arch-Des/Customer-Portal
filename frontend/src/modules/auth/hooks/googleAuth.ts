import { GOOGLE_AUTHORIZE_URL, GOOGLE_CLIENT_ID, googleRedirectUri } from '../../../shared/config/google';

const STATE_KEY = 'rs.googleSignIn.state';

/** The Google consent URL, or null when no client ID is configured. Stores a one-time `state` (CSRF check). */
export function googleSignInUrl(clientId = GOOGLE_CLIENT_ID): string | null {
  if (!clientId) return null;
  const state = crypto.randomUUID();
  sessionStorage.setItem(STATE_KEY, state);
  const params = new URLSearchParams({
    client_id: clientId,
    redirect_uri: googleRedirectUri(),
    response_type: 'code',
    scope: 'openid email profile',
    state,
    prompt: 'select_account',
  });
  return `${GOOGLE_AUTHORIZE_URL}?${params}`;
}

/** Reads the stored `state` once and removes it, so a callback URL cannot be replayed. */
export function takeGoogleState(): string | null {
  const state = sessionStorage.getItem(STATE_KEY);
  sessionStorage.removeItem(STATE_KEY);
  return state;
}

export type GoogleCallback = { code: string } | { error: string };

/** Google's redirect parameters, or an error when the redirect is not one this browser started. */
export function readGoogleCallback(search: string, expectedState: string | null): GoogleCallback {
  const params = new URLSearchParams(search);
  if (params.get('error')) return { error: 'Google sign-in was cancelled.' };
  const code = params.get('code');
  if (!code || !expectedState || params.get('state') !== expectedState) {
    return { error: 'This Google sign-in link is invalid or has already been used. Try again.' };
  }
  return { code };
}
