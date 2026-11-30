import { Router } from 'express';
import { requireAuth } from '../middleware/auth.js';
import { subscribeToChanges } from '../services/realtime.js';

export const eventsRouter = Router();

const KEEPALIVE_MS = 25_000;

// GET /api/events — Server-Sent Events stream of "changed" notifications.
// Clients authenticate with the usual Bearer header (fetch-based SSE, not
// EventSource, which cannot send headers).
eventsRouter.get('/', requireAuth, (req, res) => {
  const user = req.user as { id: string };

  res.status(200).set({
    'Content-Type': 'text/event-stream',
    'Cache-Control': 'no-cache, no-transform',
    Connection: 'keep-alive',
    'X-Accel-Buffering': 'no', // tell Nginx not to buffer the stream
  });
  res.flushHeaders();
  res.write('retry: 5000\n\n');

  const unsubscribe = subscribeToChanges(user.id, (event) => {
    res.write(`event: changed\ndata: ${JSON.stringify(event)}\n\n`);
  });
  // Comment lines keep proxies from closing an idle connection.
  const keepalive = setInterval(() => res.write(': keepalive\n\n'), KEEPALIVE_MS);

  req.on('close', () => {
    clearInterval(keepalive);
    unsubscribe();
  });
});
