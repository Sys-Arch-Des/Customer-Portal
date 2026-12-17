/** Google OAuth client for HTTP-04 (FE-S02: configuration outside the layers). The client ID is public. */
export const GOOGLE_CLIENT_ID: string = import.meta.env.VITE_GOOGLE_CLIENT_ID ?? '';

export const GOOGLE_AUTHORIZE_URL = 'https://accounts.google.com/o/oauth2/v2/auth';

/** Must equal Identity's `cp.identity.google.redirect-uri` and an authorized redirect URI in Google Cloud. */
export function googleRedirectUri(origin = window.location.origin) {
  return origin + '/auth/google/callback';
}
