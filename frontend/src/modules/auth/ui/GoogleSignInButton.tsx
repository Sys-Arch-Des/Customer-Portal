import { GOOGLE_CLIENT_ID } from '../../../shared/config/google';
import { googleSignInUrl } from '../hooks/googleAuth';

/** Starts HTTP-04 by sending the browser to Google. Hidden when no Google client ID is configured. */
export function GoogleSignInButton({ disabled = false }: { disabled?: boolean }) {
  if (!GOOGLE_CLIENT_ID) return null;

  function startGoogleSignIn() {
    const url = googleSignInUrl();
    if (url) window.location.assign(url);
  }

  return (
    <button className="rs-auth__secondary rs-auth__google" type="button" onClick={startGoogleSignIn} disabled={disabled}>
      Continue with Google
    </button>
  );
}
