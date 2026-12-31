import { useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { formatBytes } from '../services/format';
import type { StorageStats, Workspace } from '../types';
import { Glyph, type IconName } from './icons';

type Usage = StorageStats['types'][number];
/** The categories of the storage statistics, with the search filter that lists the same files. */
const CATEGORIES: { name: string; icon: IconName; filter?: string }[] = [
  { name: 'Documents', icon: 'document', filter: 'document' }, { name: 'Images', icon: 'image', filter: 'image' },
  { name: 'Video', icon: 'video', filter: 'video' }, { name: 'Audio', icon: 'audio', filter: 'audio' }, { name: 'Other', icon: 'other' },
];
const usage = (types: Usage[], name: string) => types.find((t) => t.category === name) ?? { category: name, files: 0, bytes: 0 };
const count = (files: number) => `${files} ${files === 1 ? 'file' : 'files'}`;

export function CategoryCards({ types }: { types: Usage[] }) {
  return (
    <ul className="categories">
      {CATEGORIES.filter((c) => c.filter).map((c) => {
        const { files, bytes } = usage(types, c.name);
        return (
          <li key={c.name}>
            <Link to={`/search?type=${c.filter}`} className={`category ${c.icon}`}>
              <span className="row between"><Glyph name={c.icon} size={22} /><small>{formatBytes(bytes)}</small></span>
              <span>{c.name}</span>
              <strong>{count(files)}</strong>
              <span className="row between view">View<Glyph name="arrow" /></span>
            </Link>
          </li>
        );
      })}
    </ul>
  );
}

/** Half a circle that fills up; a meter for screen readers. */
function Gauge({ workspace: w }: { workspace: Workspace }) {
  const share = w.limitBytes > 0 ? Math.min(1, (w.usedBytes + w.reservedBytes) / w.limitBytes) : 0;
  const arc = 'M 14 100 A 86 86 0 0 1 186 100';
  return (
    <div className="gauge" role="meter" aria-label={`Storage used in ${w.name}`} aria-valuemin={0} aria-valuemax={100} aria-valuenow={Math.round(share * 100)}>
      <svg viewBox="0 0 200 108" aria-hidden="true">
        <path d={arc} pathLength={100} className="track" />
        {share > 0 && <path d={arc} pathLength={100} className={share > 0.9 ? 'fill full' : 'fill'} strokeDasharray={`${Math.max(share * 100, 1)} 200`} />}
      </svg>
      <div><strong>{formatBytes(w.usedBytes)}</strong><small>of {formatBytes(w.limitBytes)} used</small></div>
    </div>
  );
}

export function StoragePanel({ workspace, types, upload }: { workspace?: Workspace; types?: Usage[]; upload?: (files: FileList) => void }) {
  const input = useRef<HTMLInputElement>(null);
  const [over, setOver] = useState(false);
  return (
    <section className="storage" aria-label="Storage">
      <h2>{workspace && workspace.type !== 'PERSONAL' ? `Storage of ${workspace.name}` : 'Cloud storage'}</h2>
      {workspace && <Gauge workspace={workspace} />}
      {types && (
        <>
          <h3>Everything you store</h3>
          <ul className="kinds">
            {CATEGORIES.map((c) => ({ ...c, ...usage(types, c.name) })).filter((c) => c.filter || c.files > 0).map((c) => (
              <li key={c.name}><span className={`kind ${c.icon}`}><Glyph name={c.icon} /></span><span>{c.name}<small className="block">{count(c.files)}</small></span><small>{formatBytes(c.bytes)}</small></li>
            ))}
          </ul>
        </>
      )}
      {upload && (
        <div className={over ? 'dropzone over' : 'dropzone'} onDragOver={(e) => { if (e.dataTransfer.types.includes('Files')) { e.preventDefault(); setOver(true); } }} onDragLeave={() => setOver(false)} onDrop={() => setOver(false)}>
          <Glyph name="upload" size={26} />
          <strong>Drop your files here</strong>
          <button className="plain" onClick={() => input.current?.click()}>or choose them</button>
          <input ref={input} type="file" multiple hidden onChange={(e) => { if (e.target.files?.length) upload(e.target.files); e.target.value = ''; }} />
        </div>
      )}
    </section>
  );
}
