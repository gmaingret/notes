import { useEffect } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { apiClient } from '../api/client';
import { useAuth } from '../contexts/AuthContext';

export type SseMessage = { event: string; data: string };

/**
 * Incremental Server-Sent Events parser. Feed it raw text chunks; it returns the
 * complete messages and keeps any trailing partial message for the next call.
 */
export function createSseParser() {
  let buffer = '';
  return (chunk: string): SseMessage[] => {
    buffer += chunk.replace(/\r\n/g, '\n');
    const messages: SseMessage[] = [];
    let sep: number;
    while ((sep = buffer.indexOf('\n\n')) !== -1) {
      const block = buffer.slice(0, sep);
      buffer = buffer.slice(sep + 2);
      let event = 'message';
      const data: string[] = [];
      for (const line of block.split('\n')) {
        if (line.startsWith(':')) continue; // keepalive comment
        if (line.startsWith('event:')) event = line.slice(6).trim();
        else if (line.startsWith('data:')) data.push(line.slice(5).trimStart());
      }
      if (data.length > 0) messages.push({ event, data: data.join('\n') });
    }
    return messages;
  };
}

const MAX_RETRY_MS = 30_000;
const INVALIDATE_DEBOUNCE_MS = 300;

/**
 * Keeps this tab in sync with the user's other devices.
 *
 * Holds a fetch-based SSE connection to /api/events (EventSource cannot send the
 * Bearer header). On a "changed" event from another device — or after
 * reconnecting, to catch up on anything missed — it invalidates all queries so
 * React Query refetches what is on screen. Events from this tab are ignored.
 */
export function useRealtimeSync() {
  const qc = useQueryClient();
  const { accessToken } = useAuth();

  useEffect(() => {
    if (!accessToken) return;

    const controller = new AbortController();
    let retryMs = 1_000;
    let retryTimer: ReturnType<typeof setTimeout> | undefined;
    let invalidateTimer: ReturnType<typeof setTimeout> | undefined;

    const invalidateSoon = () => {
      clearTimeout(invalidateTimer);
      invalidateTimer = setTimeout(() => qc.invalidateQueries(), INVALIDATE_DEBOUNCE_MS);
    };

    const connect = async () => {
      try {
        const res = await fetch('/api/events', {
          headers: {
            Authorization: `Bearer ${apiClient.getToken() ?? accessToken}`,
            'X-Client-Id': apiClient.clientId,
          },
          credentials: 'include',
          signal: controller.signal,
        });

        if (res.status === 401) {
          // Access token expired: refreshing updates accessToken, which re-runs this effect.
          await apiClient.refreshAccessToken();
          return;
        }
        if (!res.ok || !res.body) throw new Error(`events stream: HTTP ${res.status}`);

        retryMs = 1_000;
        invalidateSoon(); // catch up on changes made while disconnected

        const reader = res.body.pipeThrough(new TextDecoderStream()).getReader();
        const parse = createSseParser();
        for (;;) {
          const { value, done } = await reader.read();
          if (done) break;
          for (const msg of parse(value)) {
            if (msg.event !== 'changed') continue;
            try {
              const payload = JSON.parse(msg.data) as { origin?: string | null };
              if (payload.origin === apiClient.clientId) continue;
            } catch {
              // malformed payload: refetch anyway
            }
            invalidateSoon();
          }
        }
      } catch {
        // network error or abort — handled below
      }
      if (!controller.signal.aborted) {
        retryTimer = setTimeout(connect, retryMs);
        retryMs = Math.min(retryMs * 2, MAX_RETRY_MS);
      }
    };

    void connect();

    return () => {
      controller.abort();
      clearTimeout(retryTimer);
      clearTimeout(invalidateTimer);
    };
  }, [accessToken, qc]);
}
