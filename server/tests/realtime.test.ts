import { describe, it, expect, vi } from 'vitest';
import request from 'supertest';
import express from 'express';
import { publishOnMutation, subscribeToChanges, publishChange } from '../src/services/realtime.js';

function appWithUser(userId: string | null, status = 200) {
  const app = express();
  app.use(publishOnMutation);
  app.use((req, _res, next) => {
    if (userId) (req as unknown as { user: { id: string } }).user = { id: userId };
    next();
  });
  app.all('/x', (_req, res) => res.status(status).json({}));
  return app;
}

describe('realtime change notifications', () => {
  it('delivers events only to the matching user and stops after unsubscribe', () => {
    const a = vi.fn();
    const b = vi.fn();
    const unsubA = subscribeToChanges('user-a', a);
    const unsubB = subscribeToChanges('user-b', b);

    publishChange('user-a', 'tab-1');
    expect(a).toHaveBeenCalledWith(expect.objectContaining({ type: 'changed', origin: 'tab-1' }));
    expect(b).not.toHaveBeenCalled();

    unsubA();
    publishChange('user-a', null);
    expect(a).toHaveBeenCalledTimes(1);
    unsubB();
  });

  it('publishes after a successful mutation, with the X-Client-Id as origin', async () => {
    const listener = vi.fn();
    const unsub = subscribeToChanges('user-1', listener);
    await request(appWithUser('user-1')).patch('/x').set('X-Client-Id', 'phone');
    expect(listener).toHaveBeenCalledWith(expect.objectContaining({ origin: 'phone' }));
    unsub();
  });

  it('does not publish for reads, failures, or anonymous requests', async () => {
    const listener = vi.fn();
    const unsub = subscribeToChanges('user-1', listener);
    await request(appWithUser('user-1')).get('/x');
    await request(appWithUser('user-1', 404)).delete('/x');
    await request(appWithUser(null)).post('/x');
    expect(listener).not.toHaveBeenCalled();
    unsub();
  });
});
