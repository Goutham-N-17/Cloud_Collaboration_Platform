import { useCallback, useEffect, useRef, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { Picture } from '../components/Items';
import { Field, Form, Loaded } from '../components/ui';
import { ShareDialog } from '../features/ShareDialog';
import { uploadManager } from '../features/uploadManager';
import { useFolderName, useSession } from '../hooks/session';
import { useToast } from '../hooks/toast';
import { useGet } from '../hooks/useGet';
import { api, download, request } from '../services/api';
import { formatBytes, formatDate, humanize } from '../services/format';
import type { Activity, Comment, Item, ItemDetails, Preview, Version } from '../types';

export function FilePage() {
  const { id } = useParams();
  const details = useGet<ItemDetails>(`/files/${id}`);
  return <Loaded from={details}>{(d) => <File key={d.item.id} details={d} reload={details.reload} />}</Loaded>;
}

function File({ details: { item, permission, path }, reload }: { details: ItemDetails; reload: () => Promise<void> }) {
  const toast = useToast();
  const nameOf = useFolderName();
  const [sharing, setSharing] = useState(false);
  const input = useRef<HTMLInputElement>(null);
  const versions = useGet<Version[]>(`/files/${item.id}/versions`);
  const canEdit = permission === 'EDITOR' || permission === 'OWNER';
  const { reload: reloadVersions } = versions;
  const refresh = useCallback(() => { void reload(); void reloadVersions(); }, [reload, reloadVersions]);
  const pending = item.state === 'PROCESSING' || versions.data?.some((v) => v.status === 'QUARANTINED');
  useEffect(() => uploadManager.onDone(refresh), [refresh]);
  useEffect(() => {
    if (!pending) return;
    const timer = setInterval(refresh, 2500);
    return () => clearInterval(timer);
  }, [pending, refresh]);

  return (
    <>
      <nav className="crumbs" aria-label="Path">{path.slice(0, -1).map((c) => <Link key={c.id} to={`/folders/${c.id}`}>{nameOf(c)}</Link>)}</nav>
      <div className="heading">
        <h1>{item.name}</h1>
        <div className="row">
          {permission === 'OWNER' && <button onClick={() => setSharing(true)}>Share</button>}
          {canEdit && <button onClick={() => input.current?.click()}>Upload new version</button>}
          <input ref={input} type="file" hidden data-testid="version-input" onChange={(e) => { if (e.target.files?.length) uploadManager.add([...e.target.files], { fileId: item.id }); e.target.value = ''; }} />
          <button className="primary" disabled={item.state !== 'READY'} onClick={() => void toast.attempt(() => download(`/files/${item.id}/download-url`))}>Download</button>
        </div>
      </div>
      <p className="muted">{item.state === 'READY' && `${formatBytes(item.sizeBytes)} · `}{item.ownerName} · changed {formatDate(item.modifiedAt)}</p>
      <div className="columns">
        <div>
          <section className="card preview" aria-label="Preview">
            {item.state === 'PROCESSING' && <p role="status">This file is being checked for damage and malware. It opens as soon as that is done.</p>}
            {item.state === 'BLOCKED' && <p role="alert">This file was blocked because it did not pass the security check.</p>}
            {item.state === 'READY' && <PreviewPane key={versions.data?.find((v) => v.current)?.id} item={item} />}
          </section>
          <Comments file={item.id} canComment={permission !== 'VIEWER'} />
        </div>
        <div>
          <section className="card">
            <h2>Versions</h2>
            <Loaded from={versions}>
              {(list) => (
                <ul className="lines">
                  {list.map((v) => (
                    <li key={v.id}>
                      <div>
                        <strong>Version {v.versionNumber}</strong>{v.current && <span className="tag">Current</span>}
                        {v.status === 'QUARANTINED' && <span className="tag">Checking…</span>}{v.status === 'REJECTED' && <span className="tag bad">Blocked</span>}
                        <small className="block">{formatDate(v.createdAt)} · {v.createdByName} · {formatBytes(v.sizeBytes)}{v.restoredFrom && ` · restored from version ${v.restoredFrom}`}</small>
                      </div>
                      {v.status === 'AVAILABLE' && !v.current && (
                        <div className="row">
                          <button className="small" onClick={() => void toast.attempt(() => download(`/files/${item.id}/versions/${v.id}/download-url`))}>Download</button>
                          {canEdit && <button className="small" onClick={() => void toast.attempt(async () => { await api.post(`/files/${item.id}/versions/${v.id}/restore`); refresh(); }, `Version ${v.versionNumber} was restored as a new version`)}>Restore</button>}
                        </div>
                      )}
                    </li>
                  ))}
                </ul>
              )}
            </Loaded>
          </section>
          <ActivityList path={`/files/${item.id}/activity`} />
        </div>
      </div>
      {sharing && <ShareDialog item={item} onClose={() => setSharing(false)} />}
    </>
  );
}

export function ActivityList({ path }: { path: string }) {
  const activity = useGet<Activity[]>(path);
  return (
    <section className="card">
      <h2>Activity</h2>
      <Loaded from={activity} empty="No activity yet.">
        {(list) => <ul className="lines">{list.slice(0, 20).map((a) => <li key={a.id}><span>{humanize(a.action)}: {a.fileName}<small className="block">{a.actorName ?? 'System'}, {formatDate(a.createdAt)}</small></span></li>)}</ul>}
      </Loaded>
    </section>
  );
}

function PreviewPane({ item }: { item: Item }) {
  const media = /^(video\/(mp4|webm)|audio\/(mpeg|ogg|wav))$/.test(item.contentType ?? '');
  const preview = useGet<Preview>(media ? null : `/files/${item.id}/preview`);
  const { reload } = preview;
  const waiting = !media && (preview.data?.status === 'PENDING' || (preview.error !== undefined && !preview.data));
  useEffect(() => {
    if (!waiting) return;
    const timer = setInterval(() => void reload(), 2000);
    return () => clearInterval(timer);
  }, [waiting, reload]);
  if (media) return <Player item={item} />;
  if (preview.data?.status === 'READY') {
    const path = `/files/${item.id}/preview/content`;
    return preview.data.contentType?.startsWith('image/') ? <Picture path={path} alt={`Preview of ${item.name}`} /> : <TextPreview path={path} />;
  }
  if (preview.data?.status === 'FAILED') return <p>No preview: {preview.data.errorMessage ?? 'the file could not be read'}. You can still download it.</p>;
  if (preview.data?.status === 'UNSUPPORTED') return <p>There is no preview for this type of file.</p>;
  return <p role="status">The preview is being created…</p>;
}

function TextPreview({ path }: { path: string }) {
  const [text, setText] = useState<string>();
  useEffect(() => {
    const abort = new AbortController();
    request(path, { signal: abort.signal }).then((r) => r.text()).then(setText).catch(() => undefined);
    return () => abort.abort();
  }, [path]);
  return <pre>{text}</pre>;
}

/** Plays from a short-lived address. When it has expired, a new one is fetched at the same position. */
function Player({ item }: { item: Item }) {
  const ref = useRef<HTMLVideoElement>(null);
  const [failed, setFailed] = useState(false);
  const lastTry = useRef(0);
  const open = useCallback(async (position: number, play: boolean) => {
    lastTry.current = Date.now();
    try {
      const { url } = await api.post<{ url: string }>(`/files/${item.id}/download-url?inline=true`);
      const player = ref.current;
      if (!player) return;
      player.src = url;
      player.currentTime = position;
      if (play) await player.play();
    } catch {
      setFailed(true);
    }
  }, [item.id]);
  useEffect(() => { void open(0, false); }, [open]);
  if (failed) return <p>This file cannot be played here. You can still download it.</p>;
  return (
    <video ref={ref} controls aria-label={item.name} onError={(e) => {
      if (Date.now() - lastTry.current < 5000) setFailed(true);
      else void open(e.currentTarget.currentTime, true);
    }} />
  );
}

function Comments({ file, canComment }: { file: string; canComment: boolean }) {
  const { me } = useSession();
  const toast = useToast();
  const comments = useGet<Comment[]>(`/files/${file}/comments`);
  const [replyTo, setReplyTo] = useState<string | null>(null);
  const [editing, setEditing] = useState<string | null>(null);
  const [round, setRound] = useState(0);
  const path = `/files/${file}/comments`;
  const add = (parent: string | null) => async (data: FormData) => {
    await api.post(path, { content: data.get('content'), parentCommentId: parent });
    setReplyTo(null);
    setRound((r) => r + 1);
    await comments.reload();
  };
  const one = (c: Comment) => (
    <div className="comment">
      {c.deletedAt ? <p className="muted">This comment was deleted.</p> : editing === c.id
        ? <Form label="Save" submit={async (d) => { await api.patch(`${path}/${c.id}`, { content: d.get('content') }); setEditing(null); await comments.reload(); }}><Field label="Comment" name="content" defaultValue={c.content} required maxLength={4000} autoFocus /></Form>
        : <><small><strong>{c.authorName}</strong> {formatDate(c.createdAt)}{c.editedAt && ' (edited)'}</small><p>{c.content}</p></>}
      {!c.deletedAt && editing !== c.id && (
        <div className="row">
          {canComment && !c.parentCommentId && <button className="plain" onClick={() => setReplyTo(c.id)}>Reply</button>}
          {c.authorId === me!.id && canComment && <><button className="plain" onClick={() => setEditing(c.id)}>Edit</button><button className="plain" onClick={() => void toast.attempt(async () => { await api.delete(`${path}/${c.id}`); await comments.reload(); })}>Delete</button></>}
        </div>
      )}
    </div>
  );
  return (
    <section className="card">
      <h2>Comments</h2>
      {canComment && <Form key={round} label="Comment" submit={add(null)}><Field label="Add a comment" name="content" required maxLength={4000} /></Form>}
      <Loaded from={comments} empty="No comments yet.">
        {(list) => (
          <ul className="comments">
            {list.filter((c) => !c.parentCommentId).map((c) => (
              <li key={c.id}>
                {one(c)}
                <ul>{list.filter((r) => r.parentCommentId === c.id).map((r) => <li key={r.id}>{one(r)}</li>)}</ul>
                {replyTo === c.id && <Form label="Reply" submit={add(c.id)}><Field label="Your reply" name="content" required maxLength={4000} autoFocus /></Form>}
              </li>
            ))}
          </ul>
        )}
      </Loaded>
    </section>
  );
}
