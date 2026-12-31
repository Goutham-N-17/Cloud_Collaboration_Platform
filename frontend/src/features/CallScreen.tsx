import { useEffect, useRef, useState } from 'react';
import { Avatar, Glyph, type IconName } from '../components/icons';
import { formatDuration } from '../services/format';
import type { CallEngine } from '../services/callEngine';
import type { Call, PublicUser } from '../types';

export function IncomingCall({ call, onAccept, onReject }: { call: Call; onAccept: () => Promise<void>; onReject: () => void }) {
  const [answering, setAnswering] = useState(false);
  return (
    <div className="incoming" role="alertdialog" aria-label={`Incoming call from ${call.caller.displayName}`}>
      <Avatar name={call.caller.displayName} id={call.caller.id} version={call.caller.avatar} />
      <strong>{call.caller.displayName}</strong>
      <span>is calling you…</span>
      <div className="row">
        <button className="danger" onClick={onReject} disabled={answering}>Decline</button>
        <button className="accept" autoFocus disabled={answering} onClick={() => { setAnswering(true); void onAccept().finally(() => setAnswering(false)); }}>Accept</button>
      </div>
    </div>
  );
}

function Video({ stream, muted, label }: { stream: MediaStream; muted?: boolean; label: string }) {
  const ref = useRef<HTMLVideoElement>(null);
  useEffect(() => { if (ref.current && ref.current.srcObject !== stream) ref.current.srcObject = stream; }, [stream]);
  return <video ref={ref} autoPlay playsInline muted={muted} aria-label={label} />;
}

function Control({ icon, label, onClick, ...rest }: { icon: IconName; label: string } & React.ButtonHTMLAttributes<HTMLButtonElement>) {
  return <button onClick={onClick} {...rest}><span className="round"><Glyph name={icon} size={22} /></span>{label}</button>;
}

const STATUS: Partial<Record<Call['status'], string>> = { INITIATED: 'Calling…', RINGING: 'Ringing…', CONNECTING: 'Connecting…', RECONNECTING: 'Connection lost, reconnecting…' };

export function CallScreen({ call, peer, local, engine, onHangUp }: { call: Call; peer: PublicUser; local: MediaStream; engine: CallEngine | null; onHangUp: () => void }) {
  const [mic, setMic] = useState(true);
  const [camera, setCamera] = useState(true);
  const [small, setSmall] = useState(false);
  const [grid, setGrid] = useState(true);
  const [seconds, setSeconds] = useState(0);
  const [path, setPath] = useState<string | null>(null);
  const hasCamera = local.getVideoTracks().length > 0;
  const peerHasCamera = (engine?.remote.getVideoTracks().length ?? 0) > 0;

  useEffect(() => {
    if (!call.connectedAt) return;
    const begin = Date.now();
    const timer = setInterval(() => {
      setSeconds(Math.floor((Date.now() - begin) / 1000));
      void engine?.path().then(setPath);
    }, 1000);
    return () => clearInterval(timer);
  }, [call.connectedAt, engine]);

  return (
    <section className={`call${small ? ' small' : ''}${grid && !small ? ' grid' : ''}`} aria-label={`Call with ${peer.displayName}`} data-status={call.status} data-path={path ?? ''}>
      <header>
        <strong>{call.connectedAt ? '2 people in call' : peer.displayName}</strong>
        <span role="status">{STATUS[call.status] ?? formatDuration(seconds)}</span>
        {!small && <button className="plain" onClick={() => setGrid(!grid)}><Glyph name={grid ? 'expand' : 'grid'} />{grid ? 'Speaker view' : 'Grid view'}</button>}
        <button className="plain" onClick={() => setSmall(!small)}><Glyph name={small ? 'expand' : 'shrink'} />{small ? 'Enlarge' : 'Minimize'}</button>
      </header>
      <div className="stage">
        <div className="tile">
          {/* The element also plays the sound, so it stays when there is no picture. */}
          {engine && <Video stream={engine.remote} label={`Video of ${peer.displayName}`} />}
          {peerHasCamera ? <span className="name">{peer.displayName}</span> : <span className="nobody"><Avatar name={peer.displayName} id={peer.id} version={peer.avatar} />{peer.displayName}</span>}
        </div>
        <div className="tile you">
          {hasCamera && camera ? <><Video stream={local} muted label="Your camera" /><span className="name"><Glyph name={mic ? 'mic' : 'mic-off'} />You</span></>
            : <><span className="nobody">You</span><span className="name"><Glyph name={mic ? 'mic' : 'mic-off'} /></span></>}
        </div>
      </div>
      <footer>
        <Control icon={hasCamera && camera ? 'video' : 'video-off'} label={!hasCamera ? 'No camera' : camera ? 'Turn off' : 'Turn on'} title={hasCamera ? 'Camera' : 'No camera was found'} className={hasCamera && !camera ? 'off' : ''} disabled={!hasCamera}
          onClick={() => { local.getVideoTracks().forEach((t) => { t.enabled = !camera; }); setCamera(!camera); }} />
        <Control icon={mic ? 'mic' : 'mic-off'} label={mic ? 'Mute' : 'Unmute'} className={mic ? '' : 'off'} onClick={() => { local.getAudioTracks().forEach((t) => { t.enabled = !mic; }); setMic(!mic); }} />
        <Control icon="hangup" label="Hang up" className="end" onClick={onHangUp} />
      </footer>
    </section>
  );
}
