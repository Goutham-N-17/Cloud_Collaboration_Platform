import { useState } from 'react';
import { Link } from 'react-router-dom';
import { Dialog, Field, Form, Meter } from '../components/ui';
import { useSession } from '../hooks/session';
import { useToast } from '../hooks/toast';
import { useGet } from '../hooks/useGet';
import { api } from '../services/api';
import { formatBytes, formatDate, humanize } from '../services/format';
import type { Invitation } from '../types';

export function Workspaces() {
  const { workspaces, reloadWorkspaces } = useSession();
  const toast = useToast();
  const [creating, setCreating] = useState(false);
  const invitations = useGet<Invitation[]>('/invitations');
  const answer = (id: string, action: 'accept' | 'reject') => toast.attempt(async () => { await api.post(`/invitations/${id}/${action}`); await Promise.all([invitations.reload(), reloadWorkspaces()]); });
  return (
    <>
      <div className="heading"><h1>Workspaces</h1><button className="primary" onClick={() => setCreating(true)}>New team workspace</button></div>
      {invitations.data?.map((i) => (
        <div className="notice row between" key={i.id}>
          <span><strong>{i.invitedBy}</strong> invites you to <strong>{i.workspaceName}</strong> as {humanize(i.role).toLowerCase()}. Valid until {formatDate(i.expiresAt)}.</span>
          <span className="row"><button className="small" onClick={() => void answer(i.id, 'reject')}>Decline</button><button className="primary small" onClick={() => void answer(i.id, 'accept')}>Join</button></span>
        </div>
      ))}
      <ul className="cards">
        {workspaces.map((w) => (
          <li className="card" key={w.id}>
            <h2><Link to={`/folders/${w.rootFolderId}`}>{w.name}</Link></h2>
            <p className="muted">{w.type === 'PERSONAL' ? 'Only you' : `${w.memberCount} ${w.memberCount === 1 ? 'member' : 'members'} · you are ${humanize(w.role).toLowerCase()}`}</p>
            <Meter used={w.usedBytes} reserved={w.reservedBytes} limit={w.limitBytes} label={`Storage used in ${w.name}`} />
            <small>{formatBytes(w.usedBytes)} of {formatBytes(w.limitBytes)}</small>
            {w.type === 'TEAM' && <p><Link to={`/workspaces/${w.id}`}>Members and activity</Link></p>}
          </li>
        ))}
      </ul>
      {creating && (
        <Dialog title="New team workspace" onClose={() => setCreating(false)}>
          <Form label="Create" submit={async (d) => { await api.post('/workspaces', { name: d.get('name') }); await reloadWorkspaces(); setCreating(false); }}><Field label="Name" name="name" required maxLength={80} autoFocus /></Form>
        </Dialog>
      )}
    </>
  );
}
