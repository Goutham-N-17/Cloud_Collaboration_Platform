import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { api, restoreSession, setSessionEndHandler, signIn, signOut } from '../services/api';
import { realtime } from '../services/realtime';
import type { Me, Workspace } from '../types';
import { messageOf } from './useGet';

interface Session {
  me: Me | null;
  setMe: (me: Me) => void;
  workspaces: Workspace[];
  reloadWorkspaces: () => Promise<void>;
  enter: (path: '/auth/login' | '/auth/register', body: unknown) => Promise<void>;
  leave: () => Promise<void>;
}

const Context = createContext<Session | null>(null);

export function SessionProvider({ children }: { children: ReactNode }) {
  const [me, setMe] = useState<Me | null>(null);
  const [workspaces, setWorkspaces] = useState<Workspace[]>([]);
  const [status, setStatus] = useState<'starting' | 'ready' | string>('starting');
  const started = useRef(false);

  const reloadWorkspaces = useCallback(async () => { setWorkspaces(await api.get<Workspace[]>('/workspaces')); }, []);

  const start = useCallback(async () => {
    setStatus('starting');
    try {
      const user = await restoreSession();
      if (user) await reloadWorkspaces();
      setMe(user);
      setStatus('ready');
    } catch (error) {
      setStatus(messageOf(error));
    }
  }, [reloadWorkspaces]);

  useEffect(() => {
    setSessionEndHandler(() => setMe(null));
    if (!started.current) {
      started.current = true;
      void start();
    }
  }, [start]);

  const userId = me?.id;
  useEffect(() => {
    if (!userId) return;
    realtime.start();
    return () => realtime.stop();
  }, [userId]);

  const value = useMemo<Session>(() => ({
    me, setMe, workspaces, reloadWorkspaces,
    enter: async (path, body) => {
      const user = await signIn(path, body);
      await reloadWorkspaces();
      setMe(user);
    },
    leave: async () => {
      try {
        await signOut();
      } finally {
        setMe(null);
        setWorkspaces([]);
      }
    },
  }), [me, workspaces, reloadWorkspaces]);

  if (status === 'starting') return <div className="splash" role="status">Loading…</div>;
  if (status !== 'ready') return <div className="splash"><p>{status}</p><button onClick={() => void start()}>Try again</button></div>;
  return <Context.Provider value={value}>{children}</Context.Provider>;
}

export const useSession = () => useContext(Context)!;

/** The top folder of a workspace has no name of its own; people know it by the name of the workspace. */
export function useFolderName() {
  const { workspaces } = useSession();
  return (folder: { id: string; name: string }) => workspaces.find((w) => w.rootFolderId === folder.id)?.name ?? folder.name;
}
