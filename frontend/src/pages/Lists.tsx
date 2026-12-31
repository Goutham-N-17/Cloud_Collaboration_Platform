import { Items } from '../components/Items';
import { Loaded } from '../components/ui';
import { useGet } from '../hooks/useGet';
import type { Item } from '../types';

function List({ title, path, empty }: { title: string; path: string; empty: string }) {
  const list = useGet<Item[]>(path);
  return <><h1>{title}</h1><Loaded from={list} empty={empty}>{(items) => <Items items={items} changed={() => void list.reload()} />}</Loaded></>;
}

export const Shared = () => <List title="Shared with me" path="/files/shared-with-me" empty="Nobody has shared anything with you yet." />;
export const Favourites = () => <List title="Favourites" path="/files/favourites" empty="Mark files or folders as favourites to find them here." />;
export const Recent = () => <List title="Recent" path="/files/recent" empty="Files that changed recently appear here." />;
