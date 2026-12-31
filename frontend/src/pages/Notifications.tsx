import { useOutletContext } from 'react-router-dom';
import { Loaded } from '../components/ui';
import { useToast } from '../hooks/toast';
import { useGet } from '../hooks/useGet';
import { api } from '../services/api';
import { formatDate, humanize } from '../services/format';
import type { Notification } from '../types';

export function describe(type: string, d: Record<string, string>): string {
  switch (type) {
    case 'MISSED_CALL': return `Missed call from ${d.caller}`;
    case 'COMMENT_ADDED': return `${d.author} commented on ${d.file}`;
    case 'SHARED_WITH_YOU': return `${d.sharedBy} shared ${d.file} with you`;
    case 'WORKSPACE_INVITATION': return `${d.invitedBy} invited you to ${d.workspace}`;
    case 'MEMBER_JOINED': return `${d.member} joined ${d.workspace}`;
    case 'FILE_BLOCKED': return `${d.file} was blocked by the security check (${d.reason})`;
    case 'FILE_CHECK_FAILED': return `${d.file} could not be checked and stays locked`;
    default: return humanize(type);
  }
}

export function Notifications() {
  const toast = useToast();
  const { reloadNotifications } = useOutletContext<{ reloadNotifications: () => Promise<void> }>();
  const list = useGet<Notification[]>('/notifications');
  const act = (action: () => Promise<unknown>) => toast.attempt(async () => { await action(); await Promise.all([list.reload(), reloadNotifications()]); });
  return (
    <>
      <div className="heading"><h1>Notifications</h1>{list.data?.some((n) => !n.readAt) && <button onClick={() => void act(() => api.post('/notifications/read-all'))}>Mark all as read</button>}</div>
      <Loaded from={list} empty="No notifications.">
        {(items) => (
          <ul className="lines card">
            {items.map((n) => (
              <li key={n.id} className={n.readAt ? '' : 'unread'}>
                <span>{describe(n.type, n.payload)}<small className="block">{formatDate(n.createdAt)}</small></span>
                {!n.readAt && <button className="small" onClick={() => void act(() => api.patch(`/notifications/${n.id}/read`, undefined))}>Mark as read</button>}
              </li>
            ))}
          </ul>
        )}
      </Loaded>
    </>
  );
}
