import type { UploadSession } from '../types';
import { api, ApiError, request } from './api';

const PARALLEL_PARTS = 3;
const MAX_TRIES = 5;

export type UploadState = 'waiting' | 'uploading' | 'paused' | 'finishing' | 'done' | 'failed' | 'cancelled';
export type UploadTarget = { parentId: string } | { fileId: string };
export interface UploadProgress { state: UploadState; sentBytes: number; error?: string; fileId?: string }

const hex = (buffer: ArrayBuffer) => [...new Uint8Array(buffer)].map((b) => b.toString(16).padStart(2, '0')).join('');
export const sha256 = async (data: ArrayBuffer) => hex(await crypto.subtle.digest('SHA-256', data));
const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

/** Worth another try: no connection, overload or a damaged part. Everything else is final. */
export const isTemporary = (error: unknown) =>
  error instanceof ApiError && (error.status === 0 || error.status === 429 || error.status >= 500 || error.code === 'CHECKSUM_MISMATCH');

/**
 * Uploads one file in parts. The server's list of received parts is the only record of progress,
 * so an upload continues after a pause, a lost connection or a reloaded page.
 */
export class Upload {
  readonly key = crypto.randomUUID();
  private session: UploadSession | null;
  private abort = new AbortController();
  progress: UploadProgress = { state: 'waiting', sentBytes: 0 };

  constructor(readonly file: File, private readonly target: UploadTarget | null, private readonly changed: () => void, session: UploadSession | null = null,
    private readonly backoffMs = 1000) {
    this.session = session;
  }

  get sessionId() { return this.session?.id; }

  private set(progress: Partial<UploadProgress>) {
    this.progress = { ...this.progress, ...progress };
    this.changed();
  }

  async run(): Promise<void> {
    this.abort = new AbortController();
    const { signal } = this.abort;
    this.set({ state: 'uploading', error: undefined });
    try {
      this.session = this.session
        ? await this.retrying(signal, () => api.get<UploadSession>(`/uploads/${this.session!.id}`))
        : await this.retrying(signal, () => api.post<UploadSession>('/uploads', { ...this.target, fileName: this.file.name, sizeBytes: this.file.size }, { 'Idempotency-Key': this.key }));
      const session = this.session;
      if (session.status === 'COMPLETED') return this.finished(session);
      const received = new Map(session.receivedParts.map((p) => [p.number, p.checksum]));
      this.set({ sentBytes: session.receivedParts.reduce((sum, p) => sum + p.sizeBytes, 0) });
      const queue = Array.from({ length: session.partCount }, (_, i) => i + 1);
      const worker = async () => {
        for (let number = queue.shift(); number !== undefined; number = queue.shift()) {
          signal.throwIfAborted();
          await this.sendPart(session, number, received.get(number), signal);
        }
      };
      await Promise.all(Array.from({ length: PARALLEL_PARTS }, worker));
      this.set({ state: 'finishing' });
      this.finished(await this.retrying(signal, () => api.post<UploadSession>(`/uploads/${session.id}/complete`), 'UPLOAD_FINALIZING'));
    } catch (error) {
      if (signal.aborted) return;
      this.abort.abort();
      this.set({ state: 'failed', error: error instanceof Error ? error.message : 'The upload failed' });
    }
  }

  private finished(session: UploadSession) {
    if (session.status === 'COMPLETED') this.set({ state: 'done', sentBytes: this.file.size, fileId: session.fileId ?? undefined });
    else this.set({ state: 'failed', error: 'The target folder is no longer available' });
  }

  private async sendPart(session: UploadSession, number: number, receivedChecksum: string | undefined, signal: AbortSignal) {
    const start = (number - 1) * session.partSize;
    const blob = this.file.slice(start, Math.min(this.file.size, start + session.partSize));
    const data = await blob.arrayBuffer();
    const checksum = await sha256(data);
    if (receivedChecksum !== undefined) {
      if (receivedChecksum !== checksum) throw new Error('This is not the same file. Choose the original one or cancel the upload.');
      return;
    }
    await this.retrying(signal, () => request(`/uploads/${session.id}/parts/${number}`, {
      method: 'PUT', body: data, signal, headers: { 'X-Checksum-Sha256': checksum, 'Content-Type': 'application/octet-stream' },
    }));
    if (!signal.aborted) this.set({ sentBytes: this.progress.sentBytes + blob.size });
  }

  private async retrying<T>(signal: AbortSignal, action: () => Promise<T>, alsoRetry?: string): Promise<T> {
    for (let attempt = 1; ; attempt++) {
      signal.throwIfAborted();
      try {
        return await action();
      } catch (error) {
        const again = isTemporary(error) || (error instanceof ApiError && error.code === alsoRetry);
        if (signal.aborted || !again || attempt >= MAX_TRIES) throw error;
        await sleep(this.backoffMs * 2 ** (attempt - 1));
      }
    }
  }

  pause() {
    this.set({ state: 'paused' });
    this.abort.abort();
  }

  async cancel() {
    this.set({ state: 'cancelled' });
    this.abort.abort();
    if (this.session) await api.delete(`/uploads/${this.session.id}`);
  }
}
