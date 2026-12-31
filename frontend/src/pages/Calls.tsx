import { useEffect } from 'react';
import { Avatar } from '../components/icons';
import { Loaded } from '../components/ui';
import { isFinished, useCalls } from '../features/calls';
import { useSession } from '../hooks/session';
import { useToast } from '../hooks/toast';
import { useGet } from '../hooks/useGet';
import { api } from '../services/api';
import { formatDate, formatDuration, humanize } from '../services/format';
import type { Call } from '../types';

export function Calls() {
  const { me } = useSession();
  const { start, busy } = useCalls();
  const toast = useToast();
  const history = useGet<Call[]>('/calls/history');
  const { reload } = history;
  useEffect(() => { if (!busy) void reload(); }, [busy, reload]);
  return (
    <>
      <h1>Calls</h1>
      <Loaded from={history} empty="No calls yet. Open a team workspace or People to call someone.">
        {(list) => (
          <ul className="lines card">
            {list.map((c) => {
              const outgoing = c.caller.id === me!.id;
              const other = outgoing ? c.receiver : c.caller;
              return (
                <li key={c.id}>
                  <span className="person"><Avatar name={other.displayName} id={other.id} version={other.avatar} /><span>{other.displayName}
                    <small className="block">{outgoing ? 'Outgoing' : 'Incoming'}, {formatDate(c.startedAt)}, {c.durationSeconds !== null && c.connectedAt ? formatDuration(c.durationSeconds) : humanize(c.status).toLowerCase()}</small>
                  </span></span>
                  {isFinished(c)
                    ? <button className="small" disabled={busy} onClick={() => void start(other.id)} aria-label={`Call ${other.displayName}`}>Call</button>
                    : !busy && <button className="small danger" onClick={() => void toast.attempt(async () => { await api.post(`/calls/${c.id}/${['INITIATED', 'RINGING'].includes(c.status) ? (outgoing ? 'cancel' : 'reject') : 'end'}`); await reload(); })}>End the call in the other window</button>}
                </li>
              );
            })}
          </ul>
        )}
      </Loaded>
    </>
  );
}
