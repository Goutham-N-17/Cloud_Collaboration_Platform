import { useEffect } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { Avatar } from '../components/icons';
import { Field, Form, Loaded } from '../components/ui';
import { useCalls } from '../features/calls';
import { useSession } from '../hooks/session';
import { useToast } from '../hooks/toast';
import { useGet } from '../hooks/useGet';
import { api } from '../services/api';
import { formatDate, humanize } from '../services/format';
import { realtime } from '../services/realtime';
import type { Invitation, Member, Role } from '../types';
import { ActivityList } from './FilePage';

const ROLES: Role[] = ['ADMIN', 'EDITOR', 'COMMENTER', 'VIEWER'];

export function WorkspacePage() {
  const { id } = useParams();
  const { me, workspaces, reloadWorkspaces } = useSession();
  const { start, busy } = useCalls();
  const toast = useToast();
  const navigate = useNavigate();
  const workspace = workspaces.find((w) => w.id === id);
  const manages = workspace?.type === 'TEAM' && (workspace.role === 'OWNER' || workspace.role === 'ADMIN');
  const members = useGet<Member[]>(workspace ? `/workspaces/${id}/members` : null);
  const invitations = useGet<Invitation[]>(manages ? `/workspaces/${id}/invitations` : null);
  const { reload: reloadMembers } = members;
  const { reload: reloadInvitations } = invitations;
  useEffect(() => realtime.listen(({ type, payload }) => {
    if (type === 'NOTIFICATION' && (payload as { type: string }).type === 'MEMBER_JOINED') {
      void reloadMembers();
      void reloadInvitations();
    }
  }), [reloadMembers, reloadInvitations]);
  if (!workspace) return <div className="empty"><h1>Workspace not found</h1><Link to="/workspaces">All workspaces</Link></div>;
  const change = (action: () => Promise<unknown>) => toast.attempt(async () => { await action(); await Promise.all([members.reload(), reloadWorkspaces()]); });
  const roleOptions = workspace.role === 'OWNER' ? ROLES : ROLES.filter((r) => r !== 'ADMIN');
  return (
    <>
      <div className="heading"><h1>{workspace.name}</h1><Link className="button primary" to={`/folders/${workspace.rootFolderId}`}>Open files</Link></div>
      <div className="columns">
        <div>
          <section className="card">
            <h2>Members</h2>
            <Loaded from={members}>
              {(list) => (
                <ul className="lines">
                  {list.map((m) => (
                    <li key={m.userId}>
                      <span className="person"><Avatar name={m.displayName} id={m.userId} version={m.avatar} /><span>{m.displayName} <small>@{m.username}</small></span></span>
                      <div className="row">
                        {m.userId !== me!.id && <button className="small" disabled={busy} onClick={() => void start(m.userId)} aria-label={`Call ${m.displayName}`}>Call</button>}
                        {manages && m.role !== 'OWNER' && m.userId !== me!.id
                          ? <>
                              <select aria-label={`Role of ${m.displayName}`} value={m.role} onChange={(e) => void change(() => api.patch(`/workspaces/${id}/members/${m.userId}`, { role: e.target.value }))}>
                                {[...new Set([m.role, ...roleOptions])].map((r) => <option key={r} value={r}>{humanize(r)}</option>)}
                              </select>
                              <button className="small" onClick={() => void change(() => api.delete(`/workspaces/${id}/members/${m.userId}`))}>Remove</button>
                            </>
                          : <span className="tag">{humanize(m.role)}</span>}
                        {m.userId === me!.id && m.role !== 'OWNER' && <button className="small" onClick={() => void toast.attempt(async () => { await api.delete(`/workspaces/${id}/members/${m.userId}`); await reloadWorkspaces(); await navigate('/workspaces'); })}>Leave</button>}
                      </div>
                    </li>
                  ))}
                </ul>
              )}
            </Loaded>
          </section>
          {manages && (
            <section className="card">
              <h2>Invite someone</h2>
              <Form label="Send invitation" submit={async (d) => { await api.post(`/workspaces/${id}/invitations`, { email: d.get('email'), role: d.get('role') }); toast.show('Invitation sent'); await invitations.reload(); }}>
                <Field label="Email" name="email" type="email" required maxLength={254} />
                <label className="field"><span>Role</span><select name="role" defaultValue="EDITOR">{roleOptions.map((r) => <option key={r} value={r}>{humanize(r)}</option>)}</select></label>
              </Form>
              <ul className="lines">
                {invitations.data?.map((i) => (
                  <li key={i.id}><span>{i.invitedEmail}<small className="block">{humanize(i.role)}, valid until {formatDate(i.expiresAt)}</small></span>
                    <button className="small" onClick={() => void toast.attempt(async () => { await api.delete(`/workspaces/${id}/invitations/${i.id}`); await invitations.reload(); })}>Withdraw</button></li>
                ))}
              </ul>
            </section>
          )}
        </div>
        <ActivityList path={`/workspaces/${id}/activity`} />
      </div>
    </>
  );
}
