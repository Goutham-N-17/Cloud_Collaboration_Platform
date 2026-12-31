import type { Me } from '../types';

export class ApiError extends Error {
  constructor(readonly status: number, readonly code: string, message: string, readonly fieldErrors: Record<string, string> = {}, readonly correlationId?: string) {
    super(message);
  }
}

/** The access token lives only in memory; the refresh token is in a cookie that scripts cannot read. */
let accessToken: string | null = null;
let refreshing: Promise<boolean> | null = null;
let onSessionEnd: () => void = () => {};

export const setSessionEndHandler = (handler: () => void) => { onSessionEnd = handler; };

async function toError(response: Response): Promise<ApiError> {
  const body = await response.json().catch(() => null) as { code?: string; message?: string; correlationId?: string; fieldErrors?: Record<string, string> } | null;
  return new ApiError(response.status, body?.code ?? 'UNKNOWN', body?.message ?? 'The server could not be reached', body?.fieldErrors ?? {}, body?.correlationId);
}

async function send(path: string, init: RequestInit): Promise<Response> {
  const headers = new Headers(init.headers);
  if (accessToken) headers.set('Authorization', `Bearer ${accessToken}`);
  try {
    return await fetch(`/api/v1${path}`, { ...init, headers, credentials: 'same-origin' });
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') throw error;
    throw new ApiError(0, 'OFFLINE', 'No connection to the server');
  }
}

/** Requests that find the token expired at the same time share one refresh; rotating twice would end the session. */
export function refresh(): Promise<boolean> {
  refreshing ??= (async () => {
    // Other tabs share the cookie, so only one tab may rotate it at a time.
    const rotate = async () => {
      const response = await send('/auth/refresh', { method: 'POST', headers: { 'X-Requested-With': 'collab' } });
      if (response.ok) {
        accessToken = ((await response.json()) as { accessToken: string }).accessToken;
        return true;
      }
      if (response.status === 401) accessToken = null;
      else throw await toError(response);
      return false;
    };
    return typeof navigator !== 'undefined' && navigator.locks ? await navigator.locks.request('collab-refresh', rotate) : await rotate();
  })().finally(() => { refreshing = null; });
  return refreshing;
}

export async function request(path: string, init: RequestInit = {}): Promise<Response> {
  let response = await send(path, init);
  if (response.status === 401 && accessToken && !path.startsWith('/auth/log')) {
    if (await refresh()) response = await send(path, init);
    else onSessionEnd();
  }
  if (!response.ok) throw await toError(response);
  return response;
}

async function json<T>(method: string, path: string, body?: unknown, headers: Record<string, string> = {}): Promise<T> {
  const response = await request(path, {
    method,
    headers: body === undefined ? headers : { ...headers, 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  return (text ? JSON.parse(text) : null) as T;
}

export const api = {
  get: <T>(path: string, headers?: Record<string, string>) => json<T>('GET', path, undefined, headers),
  post: <T = void>(path: string, body?: unknown, headers?: Record<string, string>) => json<T>('POST', path, body, headers),
  patch: <T = void>(path: string, body: unknown) => json<T>('PATCH', path, body),
  put: (path: string) => json<void>('PUT', path),
  delete: (path: string) => json<void>('DELETE', path),
};

export async function signIn(path: '/auth/login' | '/auth/register', body: unknown): Promise<Me> {
  accessToken = (await api.post<{ accessToken: string }>(path, body)).accessToken;
  return api.get<Me>('/users/me');
}

export async function restoreSession(): Promise<Me | null> {
  return (await refresh()) ? api.get<Me>('/users/me') : null;
}

export async function signOut(): Promise<void> {
  try {
    await api.post('/auth/logout', undefined, { 'X-Requested-With': 'collab' });
  } finally {
    accessToken = null;
  }
}

/** Lets the browser download a file itself, so its size does not matter. */
export async function download(path: string, headers?: Record<string, string>): Promise<void> {
  const { url } = await api.post<{ url: string }>(path, undefined, headers);
  const link = document.createElement('a');
  link.href = url;
  link.download = '';
  link.click();
}
