import { EventEmitter } from 'node:events';
import type { Request, Response, NextFunction } from 'express';

/**
 * In-process change notifications, one channel per user.
 *
 * Every successful mutating API call publishes a "changed" event to that user's
 * open /api/events streams, so the user's other devices refetch right away
 * instead of waiting for their next poll. The event carries no data — clients
 * simply refetch what they display. `origin` is the X-Client-Id of the device
 * that made the change, so that device can ignore its own echo.
 *
 * Single-process only (the app runs as one container). A multi-instance setup
 * would need Postgres LISTEN/NOTIFY or Redis pub/sub here instead.
 */
export type ChangeEvent = { type: 'changed'; origin: string | null; at: number };

const bus = new EventEmitter();
bus.setMaxListeners(0);

export function publishChange(userId: string, origin: string | null): void {
  const event: ChangeEvent = { type: 'changed', origin, at: Date.now() };
  bus.emit(userId, event);
}

export function subscribeToChanges(userId: string, listener: (e: ChangeEvent) => void): () => void {
  bus.on(userId, listener);
  return () => bus.off(userId, listener);
}

const MUTATING = new Set(['POST', 'PUT', 'PATCH', 'DELETE']);

/**
 * Publishes a change for the authenticated user once a mutating request has
 * succeeded. req.user is set later by requireAuth inside the routers; it is
 * read when the response finishes.
 */
export function publishOnMutation(req: Request, res: Response, next: NextFunction): void {
  if (MUTATING.has(req.method)) {
    res.on('finish', () => {
      const user = req.user as { id?: string } | undefined;
      if (user?.id && res.statusCode < 400) {
        publishChange(user.id, req.get('X-Client-Id') ?? null);
      }
    });
  }
  next();
}
