const DEFAULT_SUPPORT_URL = 'mailto:support@roomscanner.site';

export function readActivationSupportUrl(value: string | undefined) {
  const destination = value?.trim();
  if (!destination) return DEFAULT_SUPPORT_URL;
  try {
    const url = new URL(destination);
    if (url.protocol === 'https:' && !url.username && !url.password) return url.href;
    if (url.protocol === 'mailto:' && /^[^@\s/]+@[^@\s/]+\.[^@\s/]+$/.test(url.pathname)
        && !url.search && !url.hash) return url.href;
  } catch {
    return DEFAULT_SUPPORT_URL;
  }
  return DEFAULT_SUPPORT_URL;
}

export const activationSupportUrl = readActivationSupportUrl(import.meta.env.VITE_ACTIVATION_SUPPORT_URL);
