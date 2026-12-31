import { useCallback, useEffect, useRef, useState } from 'react';
import { Field, Form, Loaded } from '../components/ui';
import { useToast } from '../hooks/toast';
import { messageOf, useGet } from '../hooks/useGet';
import { api, ApiError, download } from '../services/api';
import { formatBytes } from '../services/format';

interface Opened { accessToken: string; fileId: string; name: string; type: 'FILE' | 'FOLDER'; sizeBytes: number }
interface SharedItem { id: string; name: string; type: 'FILE' | 'FOLDER'; sizeBytes: number }

/** The page behind a public link. It works without an account. */
export function PublicLink() {
  const [token] = useState(() => location.hash.slice(1));
  const [state, setState] = useState<{ opened?: Opened; needsPassword?: boolean; error?: string }>({});
  const started = useRef(false);
  const open = useCallback(async (password?: string) => setState({ opened: await api.post<Opened>('/shared/access', { token, password }) }), [token]);
  useEffect(() => {
    if (started.current) return;
    started.current = true;
    open().catch((error: unknown) => setState(error instanceof ApiError && error.code === 'PASSWORD_REQUIRED' ? { needsPassword: true }
      : { error: error instanceof ApiError && error.status === 404 ? 'This link does not exist, has expired or was revoked.' : messageOf(error) }));
  }, [open]);
  return (
    <main className="auth">
      <div className="card wider">
        <div className="brand"><img src="/icon.svg" alt="" width="28" height="28" />Collab</div>
        {state.opened ? <Contents opened={state.opened} /> : state.needsPassword
          ? <><h1>Password needed</h1><Form label="Open" submit={(d) => open(String(d.get('password')))}><Field label="Password" name="password" type="password" required autoFocus /></Form></>
          : <p role={state.error ? 'alert' : 'status'}>{state.error ?? 'Opening…'}</p>}
      </div>
    </main>
  );
}

function Contents({ opened }: { opened: Opened }) {
  const toast = useToast();
  const [path, setPath] = useState([{ id: opened.fileId, name: opened.name }]);
  const headers = { 'X-Link-Access': opened.accessToken };
  const folder = path.at(-1)!;
  const list = useGet<SharedItem[]>(opened.type === 'FOLDER' ? `/shared/folders/${folder.id}` : null, headers);
  const get = (id: string) => void toast.attempt(() => download(`/shared/files/${id}/download-url`, headers));
  if (opened.type === 'FILE') return <><h1>{opened.name}</h1><p className="muted">{formatBytes(opened.sizeBytes)}</p><button className="primary" onClick={() => get(opened.fileId)}>Download</button></>;
  return (
    <>
      <nav className="crumbs" aria-label="Path">{path.slice(0, -1).map((p, i) => <button key={p.id} className="plain" onClick={() => setPath(path.slice(0, i + 1))}>{p.name}</button>)}</nav>
      <h1>{folder.name}</h1>
      <Loaded from={list} empty="This folder is empty.">
        {(items) => (
          <ul className="lines">
            {items.map((i) => (
              <li key={i.id}>{i.type === 'FOLDER'
                ? <button className="plain" onClick={() => setPath([...path, i])}>{i.name}/</button>
                : <><span>{i.name} <small>{formatBytes(i.sizeBytes)}</small></span><button className="small" onClick={() => get(i.id)}>Download</button></>}</li>
            ))}
          </ul>
        )}
      </Loaded>
    </>
  );
}
