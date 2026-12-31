#!/usr/bin/env node
// Measures a running installation: reads, uploads, background work and live messages. Takes about a minute.
//   node scripts/measure.mjs [url]        (Node 22 or newer; it creates its own accounts and files)
import { createHash, randomBytes } from 'node:crypto';

const site = process.argv[2] ?? 'http://localhost:8088';
const api = `${site}/api/v1`;
const PEOPLE = 8, READERS = 32, READ_MS = 15_000, LARGE = 64 * 1024 * 1024, SMALL = 30, TABS = 40, SHARES = 15;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const range = (n) => Array.from({ length: n }, (_, i) => i);
const at = (sorted, p) => sorted[Math.min(sorted.length - 1, Math.floor(sorted.length * p))].toFixed(1);
const spread = (ms) => { ms.sort((a, b) => a - b); return `median ${at(ms, 0.5)} ms, 95% below ${at(ms, 0.95)} ms, 99% below ${at(ms, 0.99)} ms`; };

async function call(token, path, options = {}) {
  const { json, headers, ...rest } = options;
  const answer = await fetch(api + path, {
    ...rest, ...(json && { body: JSON.stringify(json) }),
    headers: { ...(token && { Authorization: `Bearer ${token}` }), ...(json && { 'Content-Type': 'application/json' }), ...headers },
  });
  if (!answer.ok) throw new Error(`${rest.method ?? 'GET'} ${path}: ${answer.status} ${await answer.text()}`);
  const text = await answer.text();
  return text ? JSON.parse(text) : null;
}

async function person() {
  const username = `load${randomBytes(6).toString('hex')}`;
  const { accessToken: token } = await call(null, '/auth/register', { method: 'POST',
    json: { email: `${username}@example.test`, username, displayName: 'Load', password: randomBytes(12).toString('hex') } });
  const [drive] = await call(token, '/workspaces');
  return { token, username, workspace: drive.id, root: drive.rootFolderId };
}

async function upload(who, fileName, content) {
  const session = await call(who.token, '/uploads', { method: 'POST', headers: { 'Idempotency-Key': randomBytes(12).toString('hex') },
    json: { parentId: who.root, fileName, sizeBytes: content.length } });
  for (let n = 0; n < session.partCount; n++) {
    const part = content.subarray(n * session.partSize, (n + 1) * session.partSize);
    await call(who.token, `/uploads/${session.id}/parts/${n + 1}`, { method: 'PUT', body: part,
      headers: { 'Content-Type': 'application/octet-stream', 'X-Checksum-Sha256': createHash('sha256').update(part).digest('hex') } });
  }
  return (await call(who.token, `/uploads/${session.id}/complete`, { method: 'POST' })).fileId;
}

const people = await Promise.all(range(PEOPLE).map(person));

// 1. Background work: many small files; each needs a safety check before it is READY.
let start = performance.now();
const files = (await Promise.all(people.map(async (who) => {
  const mine = [];
  for (const n of range(SMALL)) mine.push([who, await upload(who, `note-${n}.txt`, Buffer.from(`Note ${n} `.repeat(200)))]);
  return mine;
}))).flat();
const sent = (performance.now() - start) / 1000;
for (const [who, id] of files) {
  for (let state; (state = (await call(who.token, `/files/${id}`)).item.state) !== 'READY'; await sleep(50)) {
    if (state !== 'PROCESSING') throw new Error(`A file became ${state}`);
    if (performance.now() - start > 120_000) throw new Error('The workers did not finish in two minutes');
  }
}
const done = (performance.now() - start) / 1000;
console.log(`Small files: ${files.length} uploaded in ${sent.toFixed(1)} s, all checked after ${done.toFixed(1)} s (${(files.length / done).toFixed(0)} files/s)`);

// 2. Reads: folder lists of 30 files, straight after each other.
const times = [];
start = performance.now();
await Promise.all(range(READERS).map(async (n) => {
  const who = people[n % PEOPLE];
  while (performance.now() - start < READ_MS) {
    const begin = performance.now();
    await call(who.token, `/workspaces/${who.workspace}/files?parentId=${who.root}&limit=50`);
    times.push(performance.now() - begin);
  }
}));
console.log(`Folder lists: ${(times.length / ((performance.now() - start) / 1000)).toFixed(0)} requests/s with ${READERS} readers; ${spread(times)}`);

// 3. Large uploads, everybody at once. Random bytes, so nothing can be compressed.
const large = randomBytes(LARGE);
start = performance.now();
await Promise.all(people.map((who) => upload(who, 'large.bin', large)));
console.log(`Large files: ${PEOPLE} uploads of ${LARGE / 1024 / 1024} MB at once, ${(PEOPLE * LARGE / 1024 / 1024 / ((performance.now() - start) / 1000)).toFixed(0)} MB/s together`);

// 4. Live messages: one person with many open tabs, which the proxy spreads over all API processes.
const [owner, guest] = people;
const seen = [];
let sharedAt = 0;
const tabs = await Promise.all(range(TABS).map(async () => {
  const { ticket } = await call(guest.token, '/calls/socket-ticket', { method: 'POST' });
  const tab = new WebSocket(`${site.replace('http', 'ws')}/ws?ticket=${ticket}`, { headers: { Origin: site } });
  tab.onmessage = (event) => { if (JSON.parse(event.data).type === 'NOTIFICATION') seen.push(performance.now() - sharedAt); };
  await new Promise((resolve, reject) => { tab.onopen = resolve; tab.onerror = () => reject(new Error('A socket was refused')); });
  return tab;
}));
const own = files.filter(([who]) => who === owner);
for (const n of range(SHARES)) {
  sharedAt = performance.now();
  await call(owner.token, `/files/${own[n][1]}/permissions`, { method: 'POST', json: { recipient: guest.username, level: 'VIEWER' } });
  for (let wait = 0; seen.length < TABS * (n + 1) && wait < 300; wait++) await sleep(10);
}
tabs.forEach((tab) => tab.close());
console.log(`Live messages: ${seen.length} of ${TABS * SHARES} reached ${TABS} tabs; from the click ${spread(seen)}`);
if (seen.length !== TABS * SHARES) process.exitCode = 1;
