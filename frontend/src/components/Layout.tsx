import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { Link, NavLink, Outlet, useLocation, useNavigate } from 'react-router-dom';
import { CallProvider } from '../features/calls';
import { uploadManager } from '../features/uploadManager';
import { UploadTray } from '../features/UploadTray';
import { useSession } from '../hooks/session';
import { useToast } from '../hooks/toast';
import { useGet } from '../hooks/useGet';
import { realtime } from '../services/realtime';
import type { Notification } from '../types';
import { describe } from '../pages/Notifications';
import { formatBytes } from '../services/format';
import { Avatar, Glyph } from './icons';
import { Meter } from './ui';

const LINKS = [
  ['/', 'Dashboard', 'dashboard'], ['/drive', 'My Drive', 'drive'], ['/workspaces', 'Workspaces', 'workspaces'], ['/shared', 'Shared with me', 'shared'],
  ['/favourites', 'Favourites', 'star'], ['/recent', 'Recent', 'clock'], ['/trash', 'Recycle bin', 'trash'], ['/people', 'People', 'people'],
  ['/calls', 'Calls', 'phone'], ['/settings', 'Settings', 'settings'],
] as const;

export function Layout() {
  const { me, workspaces, reloadWorkspaces, leave } = useSession();
  const toast = useToast();
  const navigate = useNavigate();
  const location = useLocation();
  const [menu, setMenu] = useState(false);
  const { data: notifications, reload } = useGet<Notification[]>('/notifications');
  const unread = notifications?.filter((n) => !n.readAt).length ?? 0;
  const drive = workspaces.find((w) => w.type === 'PERSONAL');
  const folderId = /^\/folders\/([^/]+)/.exec(location.pathname)?.[1];

  useEffect(() => setMenu(false), [location]);
  useEffect(() => {
    uploadManager.open(me!.id);
    return () => uploadManager.close();
  }, [me]);
  useEffect(() => uploadManager.onDone(() => void reloadWorkspaces().catch(() => undefined)), [reloadWorkspaces]);
  useEffect(() => realtime.listen(({ type, payload }) => {
    if (type === 'NOTIFICATION') {
      const { type: kind, details } = payload as { type: string; details: Record<string, string> };
      toast.show(describe(kind, details));
      void reload();
    } else if (type === 'CONNECTED') void reload();
  }), [reload, toast]);

  const search = useCallback((event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const text = String(new FormData(event.currentTarget).get('q') ?? '').trim();
    if (text) void navigate(`/search?q=${encodeURIComponent(text)}`);
  }, [navigate]);

  return (
    <CallProvider>
      <a className="skip" href="#main">Skip to content</a>
      <div className="app">
        <aside className={menu ? 'side open' : 'side'}>
          <NavLink to="/" className="brand"><img src="/icon.svg" alt="" width="28" height="28" />Collab</NavLink>
          <nav aria-label="Main">
            {LINKS.map(([to, label, icon]) => (
              <NavLink key={to} to={to} end={to === '/'} className={({ isActive }) => (isActive || (to === '/drive' && folderId === drive?.rootFolderId) ? 'active' : '')}><Glyph name={icon} />{label}</NavLink>
            ))}
          </nav>
          {drive && (
            <div className="quota">
              <span className="row between">My Drive<Link to="/drive">Manage</Link></span>
              <Meter used={drive.usedBytes + drive.reservedBytes} limit={drive.limitBytes} label="Storage used in My Drive" />
              <small>{formatBytes(drive.usedBytes)} of {formatBytes(drive.limitBytes)}</small>
            </div>
          )}
        </aside>
        {menu && <button className="shade" aria-label="Close menu" onClick={() => setMenu(false)} />}
        <div className="content">
          <header className="top">
            <button className="menu" aria-label="Menu" aria-expanded={menu} onClick={() => setMenu(!menu)}><Glyph name="menu" /></button>
            <form role="search" onSubmit={search}><Glyph name="search" /><input name="q" type="search" placeholder="Search names and contents" aria-label="Search files" maxLength={200} /></form>
            <NavLink to="/notifications" className="bell" aria-label={`Notifications, ${unread} unread`}><Glyph name="bell" size={20} />{unread > 0 && <b>{unread}</b>}</NavLink>
            <span className="who"><Avatar name={me!.displayName} id={me!.id} version={me!.avatar} /><span>{me!.displayName}</span></span>
            <button onClick={() => void toast.attempt(leave)}>Sign out</button>
          </header>
          <main id="main" tabIndex={-1}><Outlet context={{ reloadNotifications: reload }} /></main>
        </div>
      </div>
      <UploadTray />
    </CallProvider>
  );
}
