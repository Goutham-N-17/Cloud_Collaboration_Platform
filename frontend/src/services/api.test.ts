import { expect, test, vi } from 'vitest';
import { api, ApiError, refresh, setSessionEndHandler } from './api';

test('parallel requests with an expired token share one refresh', async () => {
  let token = 'new-1';
  let refreshes = 0;
  vi.stubGlobal('fetch', async (url: string, init: RequestInit) => {
    await new Promise((r) => setTimeout(r, 1));
    if (url.endsWith('/auth/refresh')) {
      refreshes++;
      return Response.json({ accessToken: token });
    }
    return new Headers(init.headers).get('Authorization') === `Bearer ${token}` ? Response.json({ ok: true }) : Response.json({ code: 'UNAUTHORIZED', message: '' }, { status: 401 });
  });
  await refresh();
  token = 'new-2';
  await Promise.all([api.get('/a'), api.get('/b'), api.get('/c')]);
  expect(refreshes).toBe(2);
});

test('a refused refresh ends the session', async () => {
  const ended = vi.fn();
  setSessionEndHandler(ended);
  vi.stubGlobal('fetch', async () => Response.json({ code: 'UNAUTHORIZED', message: 'no' }, { status: 401 }));
  await expect(api.get('/a')).rejects.toBeInstanceOf(ApiError);
  expect(ended).toHaveBeenCalledOnce();
});

test('errors carry code and field messages', async () => {
  vi.stubGlobal('fetch', async () => Response.json({ code: 'VALIDATION_FAILED', message: 'm', fieldErrors: { name: 'must not be blank' } }, { status: 400 }));
  await expect(api.get('/a')).rejects.toMatchObject({ status: 400, code: 'VALIDATION_FAILED', fieldErrors: { name: 'must not be blank' } });
  vi.stubGlobal('fetch', async () => { throw new TypeError(); });
  await expect(api.get('/a')).rejects.toMatchObject({ status: 0, code: 'OFFLINE' });
});
