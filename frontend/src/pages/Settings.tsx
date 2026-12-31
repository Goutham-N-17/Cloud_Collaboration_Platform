import { useRef } from 'react';
import { Avatar } from '../components/icons';
import { Field, Form, Loaded } from '../components/ui';
import { useSession } from '../hooks/session';
import { useToast } from '../hooks/toast';
import { useGet } from '../hooks/useGet';
import { api, request } from '../services/api';
import { formatDate } from '../services/format';
import type { Me, Session } from '../types';

/** Cuts the middle out of the picture and makes it small, so any photo can be chosen. */
async function shrink(file: File): Promise<Blob> {
  const source = await createImageBitmap(file).catch(() => { throw new Error('This file is not a picture that can be used'); });
  const edge = Math.min(source.width, source.height);
  const canvas = document.createElement('canvas');
  canvas.width = canvas.height = 256;
  const context = canvas.getContext('2d')!;
  context.fillStyle = '#fff';
  context.fillRect(0, 0, 256, 256);
  context.drawImage(source, (source.width - edge) / 2, (source.height - edge) / 2, edge, edge, 0, 0, 256, 256);
  source.close();
  return await new Promise((resolve, reject) => canvas.toBlob((blob) => (blob ? resolve(blob) : reject(new Error('The picture could not be read'))), 'image/png'));
}

function Portrait() {
  const { me, setMe } = useSession();
  const toast = useToast();
  const input = useRef<HTMLInputElement>(null);
  const choose = (file?: File) => {
    if (file) void toast.attempt(async () => setMe(await (await request('/users/me/avatar', { method: 'PUT', headers: { 'Content-Type': 'image/png' }, body: await shrink(file) })).json() as Me), 'Your picture was changed');
  };
  return (
    <div className="row portrait">
      <Avatar name={me!.displayName} id={me!.id} version={me!.avatar} />
      <button className="small" onClick={() => input.current?.click()}>{me!.avatar ? 'Change picture' : 'Choose a picture'}</button>
      {me!.avatar && <button className="small" onClick={() => void toast.attempt(async () => setMe(await (await request('/users/me/avatar', { method: 'DELETE' })).json() as Me), 'Your picture was removed')}>Remove picture</button>}
      <input ref={input} type="file" accept="image/*" hidden data-testid="avatar-input" onChange={(e) => { choose(e.target.files?.[0]); e.target.value = ''; }} />
    </div>
  );
}

export function Settings() {
  const { me, setMe } = useSession();
  const toast = useToast();
  const sessions = useGet<Session[]>('/auth/sessions');
  return (
    <>
      <h1>Settings</h1>
      <section className="card narrow">
        <h2>Profile</h2>
        <Portrait />
        <Form label="Save" submit={async (d) => { setMe(await api.patch<Me>('/users/me', { displayName: d.get('displayName'), emailNotifications: d.get('emailNotifications') === 'on' })); toast.show('Saved'); }}>
          <Field label="Your name" name="displayName" defaultValue={me!.displayName} required maxLength={80} />
          <Field label="Username" value={me!.username} disabled />
          <Field label="Email" value={me!.email} disabled />
          <label className="check"><input type="checkbox" name="emailNotifications" defaultChecked={me!.emailNotifications} /> Send me emails about invitations and shared files</label>
        </Form>
      </section>
      <section className="card narrow">
        <h2>Signed-in devices</h2>
        <Loaded from={sessions}>
          {(list) => (
            <ul className="lines">
              {list.map((s) => (
                <li key={s.id}>
                  <span>{s.userAgent ?? 'Unknown device'}{s.current && <span className="tag">This device</span>}<small className="block">Last used {formatDate(s.lastUsedAt)}</small></span>
                  {!s.current && <button className="small" onClick={() => void toast.attempt(async () => { await api.delete(`/auth/sessions/${s.id}`); await sessions.reload(); }, 'Signed out')}>Sign out</button>}
                </li>
              ))}
            </ul>
          )}
        </Loaded>
        <p className="muted">A device that is signed out here loses access within ten minutes.</p>
      </section>
    </>
  );
}
