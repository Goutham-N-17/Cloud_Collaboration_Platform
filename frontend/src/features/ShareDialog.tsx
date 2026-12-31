import { useState } from 'react';
import { Dialog, Field, Form, Loaded } from '../components/ui';
import { useToast } from '../hooks/toast';
import { useGet } from '../hooks/useGet';
import { api } from '../services/api';
import { formatDate } from '../services/format';
import type { Grant, Item, ShareLink } from '../types';

const LEVELS = [['VIEWER', 'Can view'], ['COMMENTER', 'Can comment'], ['EDITOR', 'Can edit']] as const;
const Levels = () => <>{LEVELS.map(([value, label]) => <option key={value} value={value}>{label}</option>)}</>;

export function ShareDialog({ item, onClose }: { item: Item; onClose: () => void }) {
  const toast = useToast();
  const grants = useGet<Grant[]>(`/files/${item.id}/permissions`);
  const links = useGet<ShareLink[]>(`/files/${item.id}/share-links`);
  const [created, setCreated] = useState<string>();
  return (
    <Dialog title={`Share “${item.name}”`} onClose={onClose}>
      <Loaded from={grants}>
        {(list) => (
          <>
            <h3>People</h3>
            <Form label="Share" submit={async (d) => { await api.post(`/files/${item.id}/permissions`, { recipient: d.get('recipient'), level: d.get('level') }); toast.show('Shared'); await grants.reload(); }}>
              <Field label="Username or email" name="recipient" required maxLength={254} autoFocus />
              <label className="field"><span>Access</span><select name="level"><Levels /></select></label>
            </Form>
            <ul className="lines">
              {list.map((g) => (
                <li key={g.id}>
                  <span>{g.displayName} <small>@{g.username}</small></span>
                  <select aria-label={`Access of ${g.displayName}`} value={g.level} onChange={(e) => void toast.attempt(async () => { await api.patch(`/files/${item.id}/permissions/${g.id}`, { level: e.target.value }); await grants.reload(); })}><Levels /></select>
                  <button className="small" onClick={() => void toast.attempt(async () => { await api.delete(`/files/${item.id}/permissions/${g.id}`); await grants.reload(); })}>Remove</button>
                </li>
              ))}
            </ul>
            <h3>Public links</h3>
            <p className="muted">Anyone with a link can view and download until it expires.</p>
            <Form label="Create link" submit={async (d) => {
              const link = await api.post<{ url: string }>(`/files/${item.id}/share-links`, { expiresInDays: Number(d.get('days')), password: d.get('password') || null });
              setCreated(link.url);
              await links.reload();
            }}>
              <Field label="Valid for (days)" name="days" type="number" min={1} max={90} defaultValue={7} required />
              <Field label="Password (optional)" name="password" type="password" maxLength={72} autoComplete="new-password" />
            </Form>
            {created && (
              <div className="notice">
                <p>Copy this link now. It is not shown again.</p>
                <input readOnly value={created} aria-label="New link" onFocus={(e) => e.target.select()} />
                <button className="small" onClick={() => void toast.attempt(() => navigator.clipboard.writeText(created), 'Copied')}>Copy</button>
              </div>
            )}
            <ul className="lines">
              {links.data?.map((l) => (
                <li key={l.id}>
                  <span>Expires {formatDate(l.expiresAt)}{l.passwordProtected && ', with password'}</span>
                  <button className="small" onClick={() => void toast.attempt(async () => { await api.delete(`/share-links/${l.id}`); await links.reload(); })}>Revoke</button>
                </li>
              ))}
            </ul>
          </>
        )}
      </Loaded>
    </Dialog>
  );
}
