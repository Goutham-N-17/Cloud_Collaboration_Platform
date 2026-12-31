import { useSearchParams } from 'react-router-dom';
import { Items } from '../components/Items';
import { Loaded } from '../components/ui';
import { useSession } from '../hooks/session';
import { usePages } from '../hooks/useGet';
import type { Item } from '../types';
import { TYPES } from './FolderPage';

export function Search() {
  const [params, setParams] = useSearchParams();
  const { workspaces } = useSession();
  const query = new URLSearchParams();
  for (const name of ['q', 'type', 'workspaceId', 'owner']) {
    const value = params.get(name);
    if (value) query.set(name, value);
  }
  const after = params.get('after');
  if (after && !Number.isNaN(Date.parse(after))) query.set('modifiedAfter', new Date(`${after}T00:00`).toISOString());
  const list = usePages<Item>(`/files/search?${query.toString()}`);
  const set = (name: string, value: string) => setParams((old) => { if (value) old.set(name, value); else old.delete(name); return old; }, { replace: true });
  return (
    <>
      <h1>{params.get('q') ? `Results for “${params.get('q')}”` : 'Search'}</h1>
      <div className="filters">
        <label>Type <select value={params.get('type') ?? ''} onChange={(e) => set('type', e.target.value)}>{TYPES.map(([v, l]) => <option key={v} value={v}>{l}</option>)}</select></label>
        <label>Workspace <select value={params.get('workspaceId') ?? ''} onChange={(e) => set('workspaceId', e.target.value)}><option value="">All</option>{workspaces.map((w) => <option key={w.id} value={w.id}>{w.name}</option>)}</select></label>
        <label>Owner <input defaultValue={params.get('owner') ?? ''} placeholder="Username" onBlur={(e) => set('owner', e.target.value.trim())} onKeyDown={(e) => { if (e.key === 'Enter') set('owner', e.currentTarget.value.trim()); }} /></label>
        <label>Changed since <input type="date" value={after ?? ''} onChange={(e) => set('after', e.target.value)} /></label>
      </div>
      <Loaded from={{ data: list.items, error: list.error, reload: list.reload }} empty="Nothing matches.">{(items) => <Items items={items} changed={() => void list.reload()} />}</Loaded>
      {list.hasMore && <button className="more" disabled={list.loadingMore} onClick={() => void list.loadMore()}>Load more</button>}
    </>
  );
}
