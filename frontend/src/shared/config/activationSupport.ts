export function readActivationSupportUrl(value: string | undefined) {
  const destination = value?.trim();
  if (!destination) return null;
  try {
    const url = new URL(destination);
    if (url.protocol === 'https:' && !url.username && !url.password) return url.href;
    if (url.protocol === 'mailto:' && /^[^@\s/]+@[^@\s/]+\.[^@\s/]+$/.test(url.pathname)
        && !url.search && !url.hash) return url.href;
  } catch {
    return null;
  }
  return null;
}

export function getActivationSupportUrl() {
  return readActivationSupportUrl(import.meta.env.VITE_ACTIVATION_SUPPORT_URL);
}
