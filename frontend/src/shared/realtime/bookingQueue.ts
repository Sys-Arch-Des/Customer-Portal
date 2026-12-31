import { Client } from '@stomp/stompjs';
import { API_BASE_URL, WS_URL } from '../config/api';
import { currentAccessToken } from '../http/httpClient';

//Listens to `/user/queue/booking-updates` until the returned function is called. It reconnects by itself
export function listenToBookingQueue({ onConnect, onMessage }: {
    //Also runs after every reconnect, so the caller can read what it missed
    onConnect: () => void;
  onMessage: (body: string) => void;
}) {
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
      client.subscribe('/user/queue/booking-updates', message => {
        if (active) onMessage(message.body);
      });
      onConnect();
    },
  });
  client.activate();
  return () => {
    active = false;
    void client.deactivate({ force: true });
  };
}