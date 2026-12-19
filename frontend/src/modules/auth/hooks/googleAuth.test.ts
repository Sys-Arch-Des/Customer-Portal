// @vitest-environment happy-dom
import { afterEach, describe, expect, it } from 'vitest';
import { googleSignInUrl, readGoogleCallback, takeGoogleState } from './googleAuth';

describe('Google sign-in redirect (HTTP-04)', () => {
  afterEach(() => sessionStorage.clear());

  it('is unavailable without a client ID', () => {
    expect(googleSignInUrl('')).toBeNull();
  });

  it('asks Google for a code with a one-time state sent back to our callback page', () => {
    const url = new URL(googleSignInUrl('client-123.apps.googleusercontent.com') ?? '');
    expect(url.origin + url.pathname).toBe('https://accounts.google.com/o/oauth2/v2/auth');
    expect(url.searchParams.get('response_type')).toBe('code');
    expect(url.searchParams.get('scope')).toBe('openid email profile');
    expect(url.searchParams.get('redirect_uri')).toBe(window.location.origin + '/auth/google/callback');

    const state = url.searchParams.get('state');
    expect(state).toBeTruthy();
    expect(takeGoogleState()).toBe(state);
    expect(takeGoogleState()).toBeNull(); // read once
  });

  it('accepts only a callback with the state this browser stored', () => {
    expect(readGoogleCallback('?code=abc&state=s1', 's1')).toEqual({ code: 'abc' });
    expect(readGoogleCallback('?code=abc&state=forged', 's1')).toHaveProperty('error');
    expect(readGoogleCallback('?code=abc&state=s1', null)).toHaveProperty('error');
    expect(readGoogleCallback('?error=access_denied&state=s1', 's1'))
      .toEqual({ error: 'Google sign-in was cancelled.' });
  });
});
