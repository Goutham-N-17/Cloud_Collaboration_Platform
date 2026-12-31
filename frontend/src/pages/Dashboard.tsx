import { useState } from 'react';
import { Link } from 'react-router-dom';
import { Items } from '../components/Items';
import { CategoryCards, StoragePanel } from '../components/Storage';
import { Loaded, Meter } from '../components/ui';
import { useSession } from '../hooks/session';
import { useGet } from '../hooks/useGet';
import { formatBytes, formatDate, humanize } from '../services/format';
import type { ActivityDay, Item, Job, StorageStats } from '../types';

export function Dashboard() {
  const { me, workspaces } = useSession();
  const storage = useGet<StorageStats>('/analytics/storage');
  const activity = useGet<ActivityDay[]>('/analytics/activity');
  const jobs = useGet<{ recent: Job[] }>('/analytics/jobs');
  const recent = useGet<Item[]>('/files/recent');
  const drive = workspaces.find((w) => w.type === 'PERSONAL');
  return (
    <div className="with-panel">
      <div>
        <h1>Hello, {me!.displayName}</h1>
        <Loaded from={storage}>{(s) => <CategoryCards types={s.types} />}</Loaded>
        <div className="heading"><h2>Recent files</h2><Link to="/recent">See all</Link></div>
        <Loaded from={recent} empty="Upload your first file in My Drive.">{(items) => <Items items={items.slice(0, 6)} changed={() => void recent.reload()} showOwner={false} />}</Loaded>
        <div className="columns even">
          <section className="card"><h2>Last 14 days</h2><Loaded from={activity}>{(days) => <ActivityChart days={days} />}</Loaded></section>
          <section className="card">
            <h2>Background work</h2>
            <Loaded from={jobs}>
              {(j) => (j.recent.length === 0 ? <p className="muted">Nothing yet.</p> : (
                <ul className="lines">
                  {j.recent.slice(0, 5).map((job) => (
                    <li key={job.id}>
                      <span>{humanize(job.jobType)}{job.resourceName && <small className="block">{job.resourceName}</small>}{job.errorMessage && <small className="block error-text">{job.errorMessage}</small>}
                        {job.nextRetryAt && !job.completedAt && <small className="block">Next try {formatDate(job.nextRetryAt)}</small>}</span>
                      <span className={['DEAD_LETTERED', 'FAILED'].includes(job.status) ? 'tag bad' : 'tag'}>{job.status === 'DEAD_LETTERED' ? 'Failed' : humanize(job.status)}</span>
                    </li>
                  ))}
                </ul>
              ))}
            </Loaded>
          </section>
        </div>
      </div>
      <aside className="panel">
        <StoragePanel workspace={drive} types={storage.data?.types} />
        {storage.data && (
          <section>
            <h3>Workspaces</h3>
            <ul className="spaces">
              {storage.data.workspaces.map((w) => (
                <li key={w.workspaceId}>
                  <span className="row between"><span>{w.name}</span><small>{formatBytes(w.usedBytes)} of {formatBytes(w.limitBytes)}</small></span>
                  <Meter used={w.usedBytes} reserved={w.reservedBytes} limit={w.limitBytes} label={`Space taken in ${w.name}`} />
                  <small>{w.files} {w.files === 1 ? 'file' : 'files'}, {formatBytes(w.retainedVersionBytes)} in older versions</small>
                </li>
              ))}
            </ul>
          </section>
        )}
      </aside>
    </div>
  );
}

const day = (iso: string) => new Date(`${iso}T00:00`).toLocaleDateString(undefined, { day: 'numeric', month: 'short' });

function ActivityChart({ days }: { days: ActivityDay[] }) {
  const [hover, setHover] = useState<number | null>(null);
  const top = Math.max(1, ...days.flatMap((d) => [d.uploads, d.downloads]));
  const shown = hover === null ? null : days[hover];
  return (
    <figure className="chart">
      <div className="legend"><span className="uploads">Uploads</span><span className="downloads">Downloads</span></div>
      <div className="plot" aria-hidden="true" onMouseLeave={() => setHover(null)}>
        <small className="top">{top}</small>
        {days.map((d, i) => (
          <div key={d.day} className="slot" onMouseEnter={() => setHover(i)}>
            <i className="uploads" style={{ height: `${(d.uploads / top) * 100}%` }} /><i className="downloads" style={{ height: `${(d.downloads / top) * 100}%` }} />
          </div>
        ))}
        {shown && <div className="tip" style={hover! < days.length / 2 ? { left: `${((hover! + 1) / days.length) * 100}%` } : { right: `${(1 - hover! / days.length) * 100}%` }}><strong>{day(shown.day)}</strong><br />{shown.uploads} uploads<br />{shown.downloads} downloads</div>}
      </div>
      <div className="axis" aria-hidden="true"><small>{days[0] && day(days[0].day)}</small><small>{days.at(-1) && day(days.at(-1)!.day)}</small></div>
      <details>
        <summary>Show as table</summary>
        <table><thead><tr><th scope="col">Day</th><th scope="col">Uploads</th><th scope="col">Downloads</th></tr></thead>
          <tbody>{days.map((d) => <tr key={d.day}><td>{day(d.day)}</td><td>{d.uploads}</td><td>{d.downloads}</td></tr>)}</tbody></table>
      </details>
    </figure>
  );
}
