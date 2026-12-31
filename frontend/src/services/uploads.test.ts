import { beforeEach, expect, test, vi } from 'vitest';
import type { UploadSession } from '../types';
import { sha256, Upload } from './uploads';

const PART = 10;
let received: Map<number, string>;
let status: UploadSession['status'];
let failures: (request: string) => Response | 'offline' | undefined;
let requests: string[];
let running = 0;
let answer: Promise<void> | undefined;

const size = 45;
const file = new File([new Uint8Array(size).map((_, i) => i)], 'data.bin');
const session = () => ({
  id: 's1', status, fileName: 'data.bin', sizeBytes: size, partSize: PART, partCount: 5, expiresAt: '', failureCode: null, fileId: status === 'COMPLETED' ? 'f1' : null,
  receivedParts: [...received].map(([number, checksum]) => ({ number, checksum, sizeBytes: number === 5 ? 5 : PART })),
});
const fail = (code: number, name = 'X') => Response.json({ code: name, message: name }, { status: code });

beforeEach(() => {
  received = new Map();
  status = 'UPLOADING';
  failures = () => undefined;
  requests = [];
  running = 0;
  answer = undefined;
  vi.stubGlobal('fetch', async (url: string, init: RequestInit) => {
    const name = `${init.method} ${url.replace('/api/v1', '')}`;
    requests.push(name);
    running++;
    await (name.startsWith('PUT') && answer ? answer : new Promise((r) => setTimeout(r, 1)));
    running--;
    init.signal?.throwIfAborted();
    const failure = failures(name);
    if (failure === 'offline') throw new TypeError('network');
    if (failure) return failure;
    const part = /PUT .*\/parts\/(\d+)$/.exec(name);
    if (part) {
      const checksum = new Headers(init.headers).get('X-Checksum-Sha256')!;
      expect(await sha256(init.body as ArrayBuffer)).toBe(checksum);
      received.set(Number(part[1]), checksum);
    }
    if (name.endsWith('/complete')) status = 'COMPLETED';
    return Response.json(session());
  });
});

const create = (existing?: UploadSession) => new Upload(file, { parentId: 'p' }, () => undefined, existing, 1);
const puts = () => requests.filter((r) => r.startsWith('PUT'));

test('sends every part once, a few at a time', async () => {
  let release = () => {};
  answer = new Promise((r) => { release = r; });
  const upload = create();
  const done = upload.run();
  await vi.waitFor(() => expect(running).toBe(3));
  await new Promise((r) => setTimeout(r, 20));
  expect(puts()).toHaveLength(3);
  release();
  await done;
  expect(upload.progress).toMatchObject({ state: 'done', sentBytes: size, fileId: 'f1' });
  expect(new Set(puts()).size).toBe(5);
  expect(puts()).toHaveLength(5);
});

test('tries again after temporary failures', async () => {
  let left = 3;
  failures = (r) => (r.startsWith('PUT') && left-- > 0 ? (left === 1 ? 'offline' : fail(503)) : undefined);
  const upload = create();
  await upload.run();
  expect(upload.progress.state).toBe('done');
  expect(puts()).toHaveLength(8);
});

test('stops at a final error and continues on request', async () => {
  failures = (r) => (r.endsWith('/parts/4') ? fail(409, 'QUOTA_EXCEEDED') : undefined);
  const upload = create();
  await upload.run();
  expect(upload.progress).toMatchObject({ state: 'failed', error: 'QUOTA_EXCEEDED' });
  const before = new Set(received.keys());
  failures = () => undefined;
  requests = [];
  await upload.run();
  expect(upload.progress).toMatchObject({ state: 'done', sentBytes: size });
  expect(puts()).toHaveLength(5 - before.size);
});

test('a paused upload sends only what is missing', async () => {
  const upload = create();
  failures = (r) => { if (r.endsWith('/parts/3')) upload.pause(); return undefined; };
  await upload.run();
  expect(upload.progress.state).toBe('paused');
  expect(requests.some((r) => r.endsWith('/complete'))).toBe(false);
  // Parts that were on their way when the pause came have ended by then.
  await new Promise((r) => setTimeout(r, 20));
  const before = received.size;
  failures = () => undefined;
  requests = [];
  await upload.run();
  expect(upload.progress).toMatchObject({ state: 'done', sentBytes: size });
  expect(puts()).toHaveLength(5 - before);
});

test('refuses to continue with a different file', async () => {
  received.set(1, 'checksum of other content');
  const upload = create(session());
  await upload.run();
  expect(upload.progress.state).toBe('failed');
  expect(upload.progress.error).toContain('not the same file');
});

test('waits while the server is finishing', async () => {
  let left = 2;
  failures = (r) => (r.endsWith('/complete') && left-- > 0 ? fail(409, 'UPLOAD_FINALIZING') : undefined);
  const upload = create();
  await upload.run();
  expect(upload.progress.state).toBe('done');
});
