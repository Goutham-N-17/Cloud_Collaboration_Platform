import { useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react';
import { messageOf } from '../hooks/useGet';

/** What a page shows while its data is loading, missing or empty. */
export function Loaded<T>({ from, empty, children }: { from: { data?: T; error?: string; reload: () => Promise<void> }; empty?: string; children: (data: T) => ReactNode }) {
  if (from.data === undefined) {
    return from.error
      ? <div className="empty" role="alert"><p>{from.error}</p><button onClick={() => void from.reload()}>Try again</button></div>
      : <div className="empty" role="status">Loading…</div>;
  }
  return (
    <>
      {from.error && <p className="notice" role="alert">Could not refresh: {from.error}</p>}
      {empty && Array.isArray(from.data) && from.data.length === 0 ? <div className="empty">{empty}</div> : children(from.data)}
    </>
  );
}

/** The browser's own dialog element: it traps the focus and closes with Escape. */
export function Dialog({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const dialog = ref.current!;
    if (!dialog.open) dialog.showModal();
    return () => dialog.close();
  }, []);
  return (
    <dialog ref={ref} aria-label={title} onCancel={(e) => { e.preventDefault(); onClose(); }}>
      <header><h2>{title}</h2><button className="plain" aria-label="Close" onClick={onClose}>×</button></header>
      {children}
    </dialog>
  );
}

/** A form that shows its error and cannot be sent twice. */
export function Form({ submit, label, children, danger }: { submit: (data: FormData) => Promise<unknown>; label: string; children?: ReactNode; danger?: boolean }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const send = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    setBusy(true);
    setError(undefined);
    try {
      await submit(data);
    } catch (failure) {
      const fields = failure instanceof Error && 'fieldErrors' in failure ? Object.entries(failure.fieldErrors as Record<string, string>) : [];
      setError(fields.length > 0 ? fields.map(([field, text]) => `${field} ${text}`).join('. ') : messageOf(failure));
    } finally {
      setBusy(false);
    }
  };
  return (
    <form onSubmit={(e) => void send(e)}>
      {children}
      {error && <p className="error-text" role="alert">{error}</p>}
      <button className={danger ? 'danger' : 'primary'} disabled={busy}>{busy ? 'Please wait…' : label}</button>
    </form>
  );
}

export function Field({ label, hint, ...input }: { label: string; hint?: string } & React.InputHTMLAttributes<HTMLInputElement>) {
  return <label className="field"><span>{label}</span><input {...input} />{hint && <small>{hint}</small>}</label>;
}

export function Meter({ used, reserved = 0, limit, label }: { used: number; reserved?: number; limit: number; label: string }) {
  const percent = limit > 0 ? Math.min(100, ((used + reserved) / limit) * 100) : 0;
  return (
    <div className={percent > 90 ? 'meter full' : 'meter'} role="meter" aria-label={label} aria-valuemin={0} aria-valuemax={100} aria-valuenow={Math.round(percent)}>
      <i style={{ width: `${percent}%` }} />
    </div>
  );
}
