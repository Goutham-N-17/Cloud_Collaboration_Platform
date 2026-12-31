import { useEffect, useRef, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { Icon, Items } from '../components/Items';
import { Glyph } from '../components/icons';
import { StoragePanel } from '../components/Storage';
import { Dialog, Field, Form, Loaded } from '../components/ui';
import { ShareDialog } from '../features/ShareDialog';
import { uploadManager } from '../features/uploadManager';
import { useFolderName, useSession } from '../hooks/session';
import { useGet, usePages } from '../hooks/useGet';
import { api } from '../services/api';
import { formatBytes } from '../services/format';
import type { Item, ItemDetails, StorageStats } from '../types';

export function FolderPage() {
  const { id } = useParams();
  const details = useGet<ItemDetails>(`/files/${id}`);
  const navigate = useNavigate();
  const isFile = details.data?.item.type === 'FILE';
  useEffect(() => { if (isFile) void navigate(`/files/${id}`, { replace: true }); }, [isFile, id, navigate]);
  return <Loaded from={details}>{(d) => (d.item.type === 'FOLDER' ? <Folder key={d.item.id} details={d} /> : null)}</Loaded>;
}

const SORTS = [['NAME', 'Name'], ['MODIFIED', 'Last modified'], ['SIZE', 'Size']] as const;
export const TYPES = [['', 'All types'], ['folder', 'Folders'], ['document', 'Documents'], ['image', 'Images'], ['video', 'Videos'], ['audio', 'Audio'], ['pdf', 'PDFs'], ['text', 'Text']] as const;

function Folder({ details: { item: folder, permission, path } }: { details: ItemDetails }) {
  const nameOf = useFolderName();
  const [sort, setSort] = useState('NAME');
  const [descending, setDescending] = useState(false);
  const [type, setType] = useState('');
  const [dialog, setDialog] = useState<'folder' | 'share' | null>(null);
  const [dragging, setDragging] = useState(false);
  const input = useRef<HTMLInputElement>(null);
  const list = usePages<Item>(`/workspaces/${folder.workspaceId}/files?parentId=${folder.id}&sort=${sort}&descending=${descending}${type && `&type=${type}`}`);
  const { reload } = list;
  const workspace = useSession().workspaces.find((w) => w.id === folder.workspaceId);
  const storage = useGet<StorageStats>('/analytics/storage');
  const recent = useGet<Item[]>(folder.parentId ? null : '/files/recent');
  const latest = recent.data?.filter((i) => i.workspaceId === folder.workspaceId && i.state === 'READY').slice(0, 6) ?? [];
  const { reload: reloadStorage } = storage;
  const { reload: reloadRecent } = recent;
  const canEdit = permission === 'EDITOR' || permission === 'OWNER';
  const upload = (files: FileList | null) => { if (files?.length) uploadManager.add([...files], { parentId: folder.id }); };
  useEffect(() => uploadManager.onDone(() => { void reload(); void reloadStorage(); void reloadRecent(); }), [reload, reloadStorage, reloadRecent]);

  return (
    <div className={dragging ? 'with-panel dropping' : 'with-panel'}
      onDragOver={(e) => { if (canEdit && e.dataTransfer.types.includes('Files')) { e.preventDefault(); setDragging(true); } }}
      onDragLeave={(e) => { if (!e.currentTarget.contains(e.relatedTarget as Node | null)) setDragging(false); }}
      onDrop={(e) => { e.preventDefault(); setDragging(false); if (canEdit) upload(e.dataTransfer.files); }}>
      <div>
      <nav className="crumbs" aria-label="Path">{path.slice(0, -1).map((c) => <Link key={c.id} to={`/folders/${c.id}`}>{nameOf(c)}</Link>)}</nav>
      <div className="heading">
        <h1>{nameOf(folder)}</h1>
        {canEdit && (
          <div className="row">
            {permission === 'OWNER' && folder.parentId && <button onClick={() => setDialog('share')}>Share</button>}
            <button onClick={() => setDialog('folder')}><Glyph name="plus" />New folder</button>
            <button className="primary" onClick={() => input.current?.click()}><Glyph name="upload" />Upload files</button>
            <input ref={input} type="file" multiple hidden data-testid="file-input" onChange={(e) => { upload(e.target.files); e.target.value = ''; }} />
          </div>
        )}
      </div>
      {latest.length > 0 && (
        <section aria-label="Recent uploads">
          <div className="heading"><h2>Recent uploads</h2><Link to="/recent">See all</Link></div>
          <ul className="recent">
            {latest.map((i) => <li key={i.id}><Link to={`/files/${i.id}`}><Icon item={i} /><span><strong>{i.name}</strong><small>{formatBytes(i.sizeBytes)}</small></span></Link></li>)}
          </ul>
        </section>
      )}
      <div className="heading list-head">
      <h2>All files</h2>
      <div className="filters">
        <label>Sort by <select value={sort} onChange={(e) => setSort(e.target.value)}>{SORTS.map(([v, l]) => <option key={v} value={v}>{l}</option>)}</select></label>
        <button className="small" onClick={() => setDescending(!descending)}>{descending ? 'Descending' : 'Ascending'}</button>
        <label>Show <select value={type} onChange={(e) => setType(e.target.value)}>{TYPES.map(([v, l]) => <option key={v} value={v}>{l}</option>)}</select></label>
      </div>
      </div>
      <Loaded from={{ data: list.items, error: list.error, reload }} empty={canEdit && !type ? 'Nothing here yet. Drop files on this page or choose “Upload files”.' : 'Nothing to show.'}>
        {(items) => <Items items={items} changed={() => { void reload(); void reloadRecent(); }} />}
      </Loaded>
      {list.hasMore && <button className="more" disabled={list.loadingMore} onClick={() => void list.loadMore()}>Load more</button>}
      </div>
      <aside className="panel"><StoragePanel workspace={workspace} types={storage.data?.types} upload={canEdit ? upload : undefined} /></aside>
      {dialog === 'share' && <ShareDialog item={folder} onClose={() => setDialog(null)} />}
      {dialog === 'folder' && (
        <Dialog title="New folder" onClose={() => setDialog(null)}>
          <Form label="Create" submit={async (d) => { await api.post(`/workspaces/${folder.workspaceId}/folders`, { parentId: folder.id, name: d.get('name') }); setDialog(null); await reload(); }}>
            <Field label="Name" name="name" required maxLength={255} autoFocus />
          </Form>
        </Dialog>
      )}
    </div>
  );
}
