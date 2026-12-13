import { describe, expect, it } from 'vitest';
import { readActivationSupportUrl } from './activationSupport';

describe('activation support destination', () => {
  it.each([' https://help.example.test/activation ', 'mailto:support@example.test'])(
    'accepts a configured support destination %s',
    (destination) => expect(readActivationSupportUrl(destination)).toBe(destination.trim()),
  );

  it.each([undefined, '', '/help', 'http://example.test', 'javascript:void(0)',
    'https://name:password@example.test', 'mailto:', 'mailto:support@example.test?subject=Activation'])(
    'uses the RoomScanner support email for a missing or invalid override %s',
    (destination) => expect(readActivationSupportUrl(destination)).toBe('mailto:support@roomscanner.site'),
  );
});
