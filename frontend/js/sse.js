/**
 * sse.js — Native Server-Sent Events (SSE) Client
 *
 * Manages connection to /sse/alerts and routes real-time push events
 * directly into the reactive AppStore.
 */

import { getAuthToken } from './api.js';
import { store } from './state.js';

let eventSource = null;
let reconnectTimer = null;
let reconnectAttempts = 0;
const MAX_RECONNECT_DELAY_MS = 15000;
const BASE_URL = 'http://localhost:8080/raktshak/sse/alerts';

export function connectSSE() {
  const token = getAuthToken();
  if (!token) {
    console.warn('[SSE] Cannot connect: not authenticated');
    return;
  }

  if (eventSource) {
    eventSource.close();
  }

  store.setSseStatus('connecting');

  // Pass auth token as query param since native EventSource doesn't support custom headers
  const url = `${BASE_URL}?auth=${encodeURIComponent(token)}`;
  console.log('[SSE] Connecting to', url);

  try {
    eventSource = new EventSource(url);

    eventSource.onopen = () => {
      console.log('[SSE] Connection opened');
      store.setSseStatus('connected');
      reconnectAttempts = 0;
      if (reconnectTimer) clearTimeout(reconnectTimer);
    };

    eventSource.onerror = (err) => {
      console.warn('[SSE] Connection lost or error:', err);
      store.setSseStatus('disconnected');
      if (eventSource) {
        eventSource.close();
        eventSource = null;
      }
      scheduleReconnect();
    };

    // Listen for custom SSE events defined in AlertEvent.AlertType
    eventSource.addEventListener('CONNECTED', (e) => {
      try {
        const data = JSON.parse(e.data);
        console.log('[SSE] Handshake acknowledged:', data);
        store.setSseStatus('connected');
      } catch (err) {
        console.error('[SSE] Error parsing CONNECTED event:', err);
      }
    });

    eventSource.addEventListener('STOCK_CRITICAL', handleAlertEvent);
    eventSource.addEventListener('STOCK_EMPTY', handleAlertEvent);
    eventSource.addEventListener('STOCK_RECOVERED', handleAlertEvent);
    eventSource.addEventListener('REQUEST_CREATED', handleAlertEvent);
    eventSource.addEventListener('MATCH_FOUND', handleAlertEvent);

    // Fallback message handler
    eventSource.onmessage = (e) => {
      if (e.data && e.data.trim().startsWith('{')) {
        try {
          const alert = JSON.parse(e.data);
          handleAlertEvent({ data: e.data });
        } catch (ignored) {}
      }
    };

  } catch (err) {
    console.error('[SSE] Failed to initialize EventSource:', err);
    scheduleReconnect();
  }
}

function handleAlertEvent(e) {
  try {
    const alert = JSON.parse(e.data);
    console.log('[SSE] Received Alert:', alert);

    // 1. Add to alerts in store
    store.addAlert(alert);

    // 2. If it's a stock change event, reactively update the inventory slot if matches
    if (alert.hospitalId && alert.bloodType && alert.component && alert.unitsAvailable !== undefined && alert.unitsAvailable >= 0) {
      store.updateInventorySlot(
        alert.hospitalId,
        alert.bloodType,
        alert.component,
        alert.unitsAvailable
      );
    }
  } catch (err) {
    console.error('[SSE] Failed to process alert message:', err);
  }
}

function scheduleReconnect() {
  if (reconnectTimer) clearTimeout(reconnectTimer);
  reconnectAttempts++;
  const delay = Math.min(1000 * Math.pow(1.5, reconnectAttempts), MAX_RECONNECT_DELAY_MS);
  console.log(`[SSE] Reconnecting in ${Math.round(delay / 1000)}s (attempt ${reconnectAttempts})...`);
  reconnectTimer = setTimeout(() => {
    connectSSE();
  }, delay);
}

export function disconnectSSE() {
  if (reconnectTimer) {
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
  }
  if (eventSource) {
    console.log('[SSE] Disconnecting EventSource');
    eventSource.close();
    eventSource = null;
  }
  store.setSseStatus('disconnected');
}
