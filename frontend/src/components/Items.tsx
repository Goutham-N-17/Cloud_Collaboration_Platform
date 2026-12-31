import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { ShareDialog } from '../features/ShareDialog';
import { useToast } from '../hooks/toast';
import { useGet } from '../hooks/useGet';
import { api, download, request } from '../services/api';
import { formatBytes, formatDate } from '../services/format';
import type { Item, ItemDetails, Page, Workspace } from '../types';
import { useFolderName, useSession } from '../hooks/session';
import { Avatar } from './icons';
import { Dialog, Field, Form, Loaded } from './ui';

/** Pictures need the Authorization header, so they are fetched and shown from memory. */
export function Picture({ path, alt, className }: { path: string; alt: string; className?: string }) {
  const [url, setUrl] = useState<string>();
  useEffect(() => {
    let current: string | undefined;
    const abort = new AbortController();
    request(path, { signal: abort.signal }).then((r) => r.blob()).then((blob) => {
      if (abort.signal.aborted) return;
      current = URL.createObjectURL(blob);
      setUrl(current);
    }).catch(() => undefined);
    return () => { abort.abort(); if (current) URL.revokeObjectURL(current); };
  }, [path]);
  return url ? <img src={url} alt={alt} className={className} /> : null;
}

const kind = (item: Item) => (item.type === 'FOLDER' ? 'folder' : /\.([a-z0-9]{1,4})$/i.exec(item.name)?.[1]?.toLowerCase() ?? 'file');

const group = ({ contentType: t }: Item) => (/^(image|video|audio)\//.exec(t ?? '')?.[1] ?? (/^text\/|pdf|document|word/.test(t ?? '') ? 'document' : 'other'));

export function Icon({ item }: { item: Item }) {
  return (
    <span className={item.type === 'FOLDER' ? 'icon folder' : `icon ${group(item)}`} aria-hidden="true">
      {item.hasThumbnail ? <Picture path={`/files/${item.id}/thumbnail`} alt="" /> : item.type === 'FOLDER' ? '' : kind(item)}
    </span>
  );
}

type Action = 'rename' | 'move' | 'copy' | 'share' | 'delete';

export function Items({ items, changed, showOwner = true }: { items: Item[]; changed: () => void; showOwner?: boolean }) {
  const [action, setAction] = useState<{ type: Action; item: Item } | null>(null);
  const close = () => setAction(null);
  const done = () => { close(); changed(); };
  // Security checks finish within moments, so the list looks again while one is running.
  const checking = items.some((i) => i.state === 'PROCESSING');
  const changedRef = useRef(changed);
  changedRef.current = changed;
  useEffect(() => {
    if (!checking) return;
    const timer = setInterval(() => changedRef.current(), 2500);
    return () => clearInterval(timer);
  }, [checking]);

  const folders = items.filter((i) => i.type === 'FOLDER');
  const files = items.filter((i) => i.type === 'FILE');
  const menu = (item: Item) => <Menu item={item} choose={(type) => setAction({ type, item })} changed={changed} />;

  return (
    <>
      {folders.length > 0 && (
        <ul className="folders" aria-label="Folders">
          {folders.map((item, n) => (
            <li key={item.id} className={`paper-${n % 4}`}>
              <Link to={`/folders/${item.id}`} aria-label={item.name}><Icon item={item} /><strong>{item.name}</strong><small>{showOwner ? `${item.ownerName} · ` : ''}{formatDate(item.modifiedAt)}</small></Link>
              {menu(item)}
            </li>
          ))}
        </ul>
      )}
      {files.length > 0 && <table className="items">
        <thead><tr><th scope="col">Name</th>{showOwner && <th scope="col" className="wide">Owner</th>}<th scope="col" className="wide">Modified</th><th scope="col" className="wide number">Size</th><th scope="col"><span className="sr">Actions</span></th></tr></thead>
        <tbody>
          {files.map((item) => (
            <tr key={item.id}>
              <td>
                <Link className="item" to={`/files/${item.id}`}><Icon item={item} /><span>{item.name}</span></Link>
                {item.state === 'PROCESSING' && <span className="tag">Checking…</span>}
                {item.state === 'BLOCKED' && <span className="tag bad">Blocked</span>}
              </td>
              {showOwner && <td className="wide"><span className="person"><Avatar name={item.ownerName} id={item.ownerId} version={item.ownerAvatar} />{item.ownerName}</span></td>}
              <td className="wide">{formatDate(item.modifiedAt)}</td>
              <td className="wide number">{item.state === 'READY' ? formatBytes(item.sizeBytes) : ''}</td>
              <td className="actions">{menu(item)}</td>
            </tr>
          ))}
        </tbody>
      </table>}
      {action && <ItemDialog type={action.type} item={action.item} close={close} done={done} />}
    </>
  );
}

function Menu({ item, choose, changed }: { item: Item; choose: (action: Action) => void; changed: () => void }) {
  const toast = useToast();
  const [open, setOpen] = useState(false);
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!open) return;
    ref.current?.querySelector<HTMLElement>('[role=menuitem]')?.focus();
    const outside = (e: MouseEvent) => { if (!ref.current?.contains(e.target as Node)) setOpen(false); };
    document.addEventListener('mousedown', outside);
    return () => document.removeEventListener('mousedown', outside);
  }, [open]);
  const keys = (event: React.KeyboardEvent) => {
    if (event.key === 'Escape') {
      setOpen(false);
      ref.current?.querySelector('button')?.focus();
    }
    if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();
      const entries = [...ref.current!.querySelectorAll<HTMLElement>('[role=menuitem]')];
      const at = entries.indexOf(document.activeElement as HTMLElement);
      entries.at((at + (event.key === 'ArrowDown' ? 1 : -1)) % entries.length)?.focus();
    }
  };
  const entry = (label: string, run: () => void) => <button role="menuitem" onClick={() => { setOpen(false); run(); }}>{label}</button>;
  return (
    <div className="dropdown" ref={ref} onKeyDown={keys}>
      <button className="plain" aria-haspopup="menu" aria-expanded={open} aria-label={`Actions for ${item.name}`} onClick={() => setOpen(!open)}>⋯</button>
      {open && (
        <div role="menu">
          {item.type === 'FILE' && item.state === 'READY' && entry('Download', () => void toast.attempt(() => download(`/files/${item.id}/download-url`)))}
          {entry('Share', () => choose('share'))}
          {entry(item.favourite ? 'Remove from favourites' : 'Add to favourites', () => void toast.attempt(async () => {
            await (item.favourite ? api.delete(`/files/${item.id}/favourite`) : api.put(`/files/${item.id}/favourite`));
            changed();
          }))}
          {entry('Rename', () => choose('rename'))}
          {entry('Move', () => choose('move'))}
          {item.type === 'FILE' && entry('Copy', () => choose('copy'))}
          {entry('Move to recycle bin', () => choose('delete'))}
        </div>
      )}
    </div>
  );
}

export function ItemDialog({ type, item, close, done }: { type: Action; item: Item; close: () => void; done: () => void }) {
  const toast = useToast();
  if (type === 'share') return <ShareDialog item={item} onClose={done} />;
  if (type === 'rename') {
    return (
      <Dialog title="Rename" onClose={close}>
        <Form label="Rename" submit={async (d) => { await api.patch(`/files/${item.id}`, { name: d.get('name'), expectedVersion: item.rowVersion }); done(); }}>
          <Field label="Name" name="name" defaultValue={item.name} required maxLength={255} autoFocus />
        </Form>
      </Dialog>
    );
  }
  if (type === 'delete') {
    return (
      <Dialog title="Move to recycle bin?" onClose={close}>
        <p>“{item.name}” will be kept in the recycle bin, where it can be restored until it is removed automatically.</p>
        <Form label="Move to recycle bin" danger submit={async () => { await api.delete(`/files/${item.id}`); toast.show(`“${item.name}” was moved to the recycle bin`); done(); }} />
      </Dialog>
    );
  }
  return (
    <FolderPicker title={type === 'move' ? `Move “${item.name}”` : `Copy “${item.name}”`} label={type === 'move' ? 'Move here' : 'Copy here'} hide={item.id} workspaceId={item.workspaceId}
      start={item.parentId} onClose={close} pick={async (folder) => {
        await api.post(`/files/${item.id}/${type}`, type === 'move' ? { targetFolderId: folder, expectedVersion: item.rowVersion } : { targetFolderId: folder });
        toast.show(type === 'move' ? 'Moved' : 'Copied');
        done();
      }} />
  );
}

function FolderPicker({ title, label, hide, workspaceId, start, pick, onClose }: {
  title: string; label: string; hide: string; workspaceId: string; start: string | null; pick: (folder: string) => Promise<void>; onClose: () => void;
}) {
  const { workspaces } = useSession();
  const nameOf = useFolderName();
  const home: Workspace | undefined = workspaces.find((w) => w.id === workspaceId);
  const [folder, setFolder] = useState(home?.rootFolderId ?? start);
  const details = useGet<ItemDetails>(folder && `/files/${folder}`);
  const list = useGet<Page<Item>>(folder && `/workspaces/${workspaceId}/files?parentId=${folder}&type=folder&limit=200`);
  return (
    <Dialog title={title} onClose={onClose}>
      <nav className="crumbs" aria-label="Folder">{details.data?.path.map((c) => <button key={c.id} className="plain" onClick={() => setFolder(c.id)}>{nameOf(c)}</button>)}</nav>
      <Loaded from={list}>
        {(page) => (
          <ul className="picker">
            {page.items.filter((i) => i.type === 'FOLDER' && i.id !== hide).map((i) => <li key={i.id}><button className="plain" onClick={() => setFolder(i.id)}>{i.name}</button></li>)}
            {page.items.every((i) => i.id === hide) && <li className="muted">No folders in here</li>}
          </ul>
        )}
      </Loaded>
      <Form label={label} submit={() => pick(folder!)} />
    </Dialog>
  );
}
