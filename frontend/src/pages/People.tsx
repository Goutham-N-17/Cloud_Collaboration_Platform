import { useState } from 'react';
import { Avatar } from '../components/icons';
import { Loaded } from '../components/ui';
import { useCalls } from '../features/calls';
import { useSession } from '../hooks/session';
import { useGet } from '../hooks/useGet';
import type { PublicUser } from '../types';

export function People() {
  const { me } = useSession();
  const [query, setQuery] = useState('');
  const results = useGet<PublicUser[]>(query ? `/users/search?q=${encodeURIComponent(query)}` : null);
  return (
    <>
      <h1>People</h1>
      <form className="filters" role="search" onSubmit={(e) => { e.preventDefault(); setQuery(String(new FormData(e.currentTarget).get('q')).trim()); }}>
        <input name="q" type="search" aria-label="Search people" placeholder="Name or username" minLength={2} maxLength={80} required /><button className="primary">Search</button>
      </form>
      {query && <Loaded from={results} empty="Nobody found.">{(list) => <ul className="lines card">{list.filter((u) => u.id !== me!.id).map((u) => <Person key={u.id} user={u} />)}</ul>}</Loaded>}
    </>
  );
}

function Person({ user }: { user: PublicUser }) {
  const { start, busy } = useCalls();
  const { data } = useGet<{ online: boolean; callable: boolean }>(`/calls/presence/${user.id}`);
  return (
    <li>
      <span className="person"><Avatar name={user.displayName} id={user.id} version={user.avatar} /><span>{user.displayName} <small>@{user.username}</small><small className="block">{!data ? '' : !data.callable ? 'You can call people who share a team workspace with you' : data.online ? 'Online' : 'Offline'}</small></span></span>
      <button className="small" disabled={busy || !data?.callable} onClick={() => void start(user.id)} aria-label={`Call ${user.displayName}`}>Call</button>
    </li>
  );
}
