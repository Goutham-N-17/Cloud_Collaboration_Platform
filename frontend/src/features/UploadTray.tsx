import { useState } from 'react';
import { Link } from 'react-router-dom';
import { useToast } from '../hooks/toast';
import { formatBytes } from '../services/format';
import type { UploadState } from '../services/uploads';
import { uploadManager, useUploads } from './uploadManager';

const LABEL: Record<UploadState, string> = { waiting: 'Waiting', uploading: 'Uploading', paused: 'Paused', finishing: 'Finishing', done: 'Uploaded', failed: 'Failed', cancelled: 'Cancelled' };

export function UploadTray() {
  const { uploads, unfinished } = useUploads();
  const toast = useToast();
  const [open, setOpen] = useState(true);
  if (uploads.length === 0 && unfinished.length === 0) return null;
  const active = uploads.filter((u) => ['waiting', 'uploading', 'finishing'].includes(u.progress.state)).length;
  return (
    <section className="tray" aria-label="Uploads">
      <header>
        <strong>{active > 0 ? `Uploading ${active} ${active === 1 ? 'file' : 'files'}` : 'Uploads'}</strong>
        <button className="plain" aria-expanded={open} onClick={() => setOpen(!open)}>{open ? 'Hide' : 'Show'}</button>
        {uploads.some((u) => ['done', 'cancelled'].includes(u.progress.state)) && <button className="plain" onClick={() => uploadManager.clear()}>Clear finished</button>}
      </header>
      {open && (
        <ul>
          {uploads.map((upload) => {
            const { state, sentBytes, error, fileId } = upload.progress;
            const percent = upload.file.size === 0 ? (state === 'done' ? 100 : 0) : Math.round((sentBytes / upload.file.size) * 100);
            return (
              <li key={upload.key}>
                <div className="row between">
                  {fileId ? <Link to={`/files/${fileId}`}>{upload.file.name}</Link> : <span className="name">{upload.file.name}</span>}
                  <small>{LABEL[state]}{state === 'uploading' && ` ${percent}%`}</small>
                </div>
                {!['done', 'cancelled'].includes(state) && <progress max={100} value={percent} aria-label={`Progress of ${upload.file.name}`} />}
                {error && <small className="error-text" role="alert">{error}</small>}
                <div className="row">
                  {state === 'uploading' && <button className="small" onClick={() => upload.pause()}>Pause</button>}
                  {state === 'paused' && <button className="small" onClick={() => uploadManager.resume(upload)}>Resume</button>}
                  {state === 'failed' && <button className="small" onClick={() => uploadManager.resume(upload)}>Try again</button>}
                  {['waiting', 'uploading', 'paused', 'failed'].includes(state) && <button className="small" onClick={() => void toast.attempt(() => upload.cancel())}>Cancel</button>}
                </div>
              </li>
            );
          })}
          {unfinished.map((entry) => (
            <li key={entry.id}>
              <div className="row between"><span className="name">{entry.name}</span><small>{formatBytes(entry.size)}, interrupted</small></div>
              <div className="row">
                <label className="button small">Choose the file to continue
                  <input type="file" className="hidden-input" onChange={(e) => { const file = e.target.files?.[0]; if (file) void toast.attempt(() => uploadManager.continueWith(entry, file)); e.target.value = ''; }} />
                </label>
                <button className="small" onClick={() => void uploadManager.forget(entry)}>Discard</button>
              </div>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
