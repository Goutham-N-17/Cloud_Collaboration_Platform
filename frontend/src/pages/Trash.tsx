import { useState } from 'react';
import { Dialog, Form, Loaded } from '../components/ui';
import { useSession } from '../hooks/session';
import { useToast } from '../hooks/toast';
import { useGet } from '../hooks/useGet';
import { api } from '../services/api';
import { formatBytes, formatDate } from '../services/format';
import type { Item } from '../types';

export function Trash() {
  const { workspaces, reloadWorkspaces } = useSession();
  const toast = useToast();
  const editable = workspaces.filter((w) => ['OWNER', 'ADMIN', 'EDITOR'].includes(w.role));
  const [chosen, setChosen] = useState<string>();
  const workspace = chosen ?? editable.find((w) => w.type === 'PERSONAL')?.id;
  const list = useGet<Item[]>(workspace ? `/workspaces/${workspace}/trash` : null);
  const [removing, setRemoving] = useState<Item | null>(null);
  return (
    <>
      <h1>Recycle bin</h1>
      <div className="filters"><label>Workspace <select value={workspace} onChange={(e) => setChosen(e.target.value)}>{editable.map((w) => <option key={w.id} value={w.id}>{w.name}</option>)}</select></label></div>
      <Loaded from={list} empty="The recycle bin is empty.">
        {(items) => (
          <ul className="lines card">
            {items.map((i) => (
              <li key={i.id}>
                <span>{i.name}<small className="block">{i.type === 'FILE' ? formatBytes(i.sizeBytes) : 'Folder'}, deleted {i.deletedAt && formatDate(i.deletedAt)}</small></span>
                <div className="row">
                  <button className="small" onClick={() => void toast.attempt(async () => { await api.post(`/trash/${i.id}/restore`); await list.reload(); }, `“${i.name}” was restored`)}>Restore</button>
                  <button className="small" onClick={() => setRemoving(i)}>Delete for good</button>
                </div>
              </li>
            ))}
          </ul>
        )}
      </Loaded>
      {removing && (
        <Dialog title="Delete for good?" onClose={() => setRemoving(null)}>
          <p>“{removing.name}” and all its versions will be deleted. This cannot be undone.</p>
          <Form label="Delete for good" danger submit={async () => { await api.delete(`/trash/${removing.id}`); setRemoving(null); await list.reload(); await reloadWorkspaces(); }} />
        </Dialog>
      )}
    </>
  );
}
