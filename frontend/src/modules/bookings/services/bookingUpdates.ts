import { Client } from '@stomp/stompjs';
import { API_BASE_URL, WS_URL } from '../../../shared/config/api';
import { currentAccessToken } from '../../../shared/http/httpClient';

/** A push invalidates the view. Only authenticated HTTP reads supply the new values. */
export function subscribeBookings(refresh: () => void) {
  const url = new URL(WS_URL, new URL(API_BASE_URL, window.location.origin));
  url.protocol = url.protocol === 'https:' ? 'wss:' : 'ws:';
  let active = true;
  const client = new Client({
    brokerURL: url.href,
    reconnectDelay: 5000,
    beforeConnect: () => {
      const token = currentAccessToken();
      client.connectHeaders = token ? { Authorization: 'Bearer ' + token } : {};
    },
    onConnect: () => {
      if (!active) return;
      client.subscribe('/user/queue/booking-updates', () => {
        if (active) refresh();
      });
      refresh(); // Catch changes between the first read and subscribe, including reconnects.
    },
  });
  client.activate();
  return () => {
    active = false;
    void client.deactivate({ force: true });
  };
}
