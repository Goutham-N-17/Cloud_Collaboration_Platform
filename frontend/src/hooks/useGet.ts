import { useCallback, useEffect, useRef, useState } from 'react';
import { api, ApiError } from '../services/api';
import type { Page } from '../types';

export const messageOf = (error: unknown) => (error instanceof ApiError || error instanceof Error ? error.message : 'Something went wrong');

/** Loads a GET resource. Reloading keeps the old data on screen; a new path clears it. */
export function useGet<T>(path: string | null, headers?: Record<string, string>) {
  const [state, setState] = useState<{ path: string | null; data?: T; error?: string }>({ path });
  const latest = useRef(0);
  const headersRef = useRef(headers);
  headersRef.current = headers;
  const reload = useCallback(async () => {
    if (path === null) return;
    const ticket = ++latest.current;
    try {
      const data = await api.get<T>(path, headersRef.current);
      if (ticket === latest.current) setState({ path, data });
    } catch (error) {
      if (ticket === latest.current) setState((old) => ({ path, data: old.path === path ? old.data : undefined, error: messageOf(error) }));
    }
  }, [path]);
  useEffect(() => { void reload(); }, [reload]);
  const current = state.path === path ? state : undefined;
  return { data: current?.data, error: current?.error, loading: path !== null && !current?.data && !current?.error, reload };
}

/** A list that is read page by page. */
export function usePages<T extends { id: string }>(path: string) {
  const first = useGet<Page<T>>(path);
  const [more, setMore] = useState<{ base?: Page<T>; items: T[]; next: string | null }>({ items: [], next: null });
  const [loadingMore, setLoadingMore] = useState(false);
  const extended = more.base === first.data && first.data !== undefined;
  const next = extended ? more.next : first.data?.nextCursor ?? null;
  const items = first.data && [...first.data.items, ...(extended ? more.items : [])];
  const loadMore = async () => {
    if (!next || loadingMore) return;
    setLoadingMore(true);
    try {
      const page = await api.get<Page<T>>(`${path}${path.includes('?') ? '&' : '?'}cursor=${encodeURIComponent(next)}`);
      setMore({ base: first.data, items: [...(extended ? more.items : []), ...page.items], next: page.nextCursor });
    } finally {
      setLoadingMore(false);
    }
  };
  return { ...first, items, hasMore: next !== null, loadMore, loadingMore };
}
