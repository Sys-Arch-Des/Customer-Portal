// @vitest-environment happy-dom
import { expect, it, vi } from 'vitest';
import { setTokenProvider } from '../../../shared/http/httpClient';
import { subscribeBookings } from './bookingUpdates';

const broker = vi.hoisted(() => ({
  activate: vi.fn(), deactivate: vi.fn(), subscribe: vi.fn(),
  beforeConnect: () => {}, onConnect: () => {}, brokerURL: '', connectHeaders: {},
}));
vi.mock('@stomp/stompjs', () => ({
  Client: class {
    constructor(config: object) { return Object.assign(broker, config); }
  },
}));

it('uses the latest JWE only in STOMP CONNECT, refreshes after reconnect and stops on unmount', () => {
  const refresh = vi.fn();
  try {
    setTokenProvider(() => 'first');
    const stop = subscribeBookings(refresh);
    broker.beforeConnect();
    expect(broker.brokerURL).toMatch(/^wss?:\/\/[^/]+\/ws$/);
    expect(broker.connectHeaders).toEqual({ Authorization: 'Bearer first' });
    broker.onConnect();
    const [destination, push] = broker.subscribe.mock.calls[0];
    expect(destination).toBe('/user/queue/booking-updates');
    push({ body: '{}' });
    setTokenProvider(() => 'second');
    broker.beforeConnect();
    broker.onConnect();
    expect(broker.connectHeaders).toEqual({ Authorization: 'Bearer second' });
    stop();
    push({ body: '{}' });
    expect(refresh).toHaveBeenCalledTimes(3);
    expect(broker.deactivate).toHaveBeenCalledOnce();
  } finally {
    setTokenProvider(() => null);
  }
});
