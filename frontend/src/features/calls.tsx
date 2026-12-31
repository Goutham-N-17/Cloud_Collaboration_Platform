import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { useSession } from '../hooks/session';
import { useToast } from '../hooks/toast';
import { api } from '../services/api';
import { CallEngine, openMedia } from '../services/callEngine';
import { realtime } from '../services/realtime';
import type { Call, CallStatus } from '../types';
import { CallScreen, IncomingCall } from './CallScreen';

const FINISHED: CallStatus[] = ['REJECTED', 'MISSED', 'CANCELLED', 'ENDED', 'FAILED'];
export const isFinished = (call: Call) => FINISHED.includes(call.status);

interface Calls { start: (userId: string) => Promise<void>; busy: boolean }
const Context = createContext<Calls | null>(null);

export function CallProvider({ children }: { children: ReactNode }) {
  const { me } = useSession();
  const toast = useToast();
  const [call, setCall] = useState<Call | null>(null);
  const [media, setMedia] = useState<MediaStream | null>(null);
  const [engine, setEngine] = useState<CallEngine | null>(null);
  const [starting, setStarting] = useState(false);
  const [, setRemoteTracks] = useState(0);
  // Events arrive outside of React's render cycle and need the values of this very moment.
  const now = useRef<{ call: Call | null; media: MediaStream | null; engine: CallEngine | null }>({ call: null, media: null, engine: null });
  const seen = useRef(new Map<string, Call>());
  const myId = me!.id;

  const put = useCallback((change: Partial<typeof now.current>) => {
    Object.assign(now.current, change);
    setCall(now.current.call);
    setMedia(now.current.media);
    setEngine(now.current.engine);
  }, []);

  const finish = useCallback(() => {
    now.current.engine?.close();
    now.current.media?.getTracks().forEach((t) => t.stop());
    put({ call: null, media: null, engine: null });
  }, [put]);

  const createEngine = useCallback((target: Call, stream: MediaStream) =>
    new CallEngine(target, target.caller.id === myId, stream, () => setRemoteTracks((n) => n + 1)), [myId]);

  const update = useCallback((next: Call) => {
    const { call: current, media: stream, engine: running } = now.current;
    if (current?.id !== next.id) return;
    if (isFinished(next)) {
      const other = next.caller.id === myId ? next.receiver : next.caller;
      const text: Partial<Record<CallStatus, string>> = {
        REJECTED: `${other.displayName} declined the call`, MISSED: next.caller.id === myId ? `${other.displayName} did not answer` : `Missed call from ${other.displayName}`,
        FAILED: 'The call was lost because the connection broke', ENDED: 'Call ended',
      };
      if (text[next.status]) toast.show(text[next.status]!);
      finish();
      return;
    }
    if (next.status === 'CONNECTING' && !running) {
      if (next.caller.id === myId && stream) put({ call: next, engine: createEngine(next, stream) });
      // Answered in another tab: this one stops ringing.
      else if (!stream) put({ call: null });
      return;
    }
    put({ call: next });
    if (next.status === 'RECONNECTING') running?.repair();
  }, [createEngine, finish, myId, put, toast]);

  useEffect(() => realtime.listen(({ type, payload }) => {
    if (type === 'CALL_INCOMING') {
      if (!now.current.call) put({ call: payload as Call });
    } else if (type === 'CALL_STATE') {
      const next = payload as Call;
      seen.current.set(next.id, next);
      update(next);
    } else if (type === 'CONNECTED') {
      // Whatever happened while the socket was down is read from the server.
      api.get<Call | null>('/calls/active').then((active) => {
        const current = now.current.call;
        if (current && active?.id !== current.id) {
          void api.get<Call>(`/calls/${current.id}`).then(update);
        } else if (current && active) {
          now.current.engine?.report();
          update(active);
        } else if (active?.status === 'RINGING' && active.receiver.id === myId) {
          put({ call: active });
        }
      }).catch(() => undefined);
    }
  }), [myId, put, update]);

  // A repair can get lost while the other side is offline, so it is repeated until the call recovers or ends.
  const reconnecting = call?.status === 'RECONNECTING';
  useEffect(() => {
    if (!reconnecting) return;
    const timer = setInterval(() => now.current.engine?.repair(), 8000);
    return () => clearInterval(timer);
  }, [reconnecting]);

  useEffect(() => finish, [finish]);

  const start = useCallback(async (userId: string) => {
    if (now.current.call || starting) return;
    setStarting(true);
    let stream: MediaStream | null = null;
    try {
      stream = await openMedia();
      const created = await api.post<Call>('/calls', { receiverId: userId });
      const latest = seen.current.get(created.id) ?? created;
      if (isFinished(created)) {
        stream.getTracks().forEach((t) => t.stop());
        toast.show(`${created.receiver.displayName} is offline and will see a missed call`);
      } else {
        put({ call: created, media: stream });
        if (latest !== created) update(latest);
      }
    } catch (error) {
      stream?.getTracks().forEach((t) => t.stop());
      toast.fail(error);
    } finally {
      setStarting(false);
    }
  }, [put, starting, toast, update]);

  const accept = async () => {
    const incoming = now.current.call!;
    try {
      const stream = await openMedia();
      if (now.current.call?.id !== incoming.id) {
        stream.getTracks().forEach((t) => t.stop());
        return;
      }
      // The engine listens before the caller learns of the answer, so no offer can be missed.
      put({ media: stream, engine: createEngine(incoming, stream) });
      const accepted = await api.post<Call>(`/calls/${incoming.id}/accept`);
      if (now.current.call?.status === 'RINGING') put({ call: accepted });
    } catch (error) {
      toast.fail(error);
      now.current.engine?.close();
      now.current.media?.getTracks().forEach((t) => t.stop());
      put({ media: null, engine: null });
    }
  };

  const hangUp = (action: 'reject' | 'cancel' | 'end') => {
    const { call: current } = now.current;
    finish();
    if (current) void toast.attempt(() => api.post(`/calls/${current.id}/${action}`));
  };

  const value = useMemo(() => ({ start, busy: starting || call !== null }), [start, starting, call]);
  return (
    <Context.Provider value={value}>
      {children}
      {call && !media && call.receiver.id === myId && <IncomingCall call={call} onAccept={accept} onReject={() => hangUp('reject')} />}
      {call && media && (
        <CallScreen call={call} peer={call.caller.id === myId ? call.receiver : call.caller} local={media} engine={engine}
          onHangUp={() => hangUp(call.status === 'RINGING' || call.status === 'INITIATED' ? 'cancel' : 'end')} />
      )}
    </Context.Provider>
  );
}

export const useCalls = () => useContext(Context)!;
