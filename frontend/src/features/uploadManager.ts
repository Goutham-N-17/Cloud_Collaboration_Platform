import { useSyncExternalStore } from 'react';
import type { UploadSession } from '../types';
import { api } from '../services/api';
import { Upload, type UploadTarget } from '../services/uploads';

const PARALLEL_FILES = 2;
interface Unfinished { id: string; name: string; size: number }

/** All uploads of this tab. It lives outside React so that uploads continue while pages change. */
export class UploadManager {
  uploads: Upload[] = [];
  /** Uploads that a reload interrupted. The browser forgets the file, so the user has to choose it again. */
  unfinished: Unfinished[] = [];
  private snapshot = { uploads: this.uploads, unfinished: this.unfinished };
  private listeners = new Set<() => void>();
  private doneListeners = new Set<() => void>();
  private user = '';

  private get storageKey() { return `collab.uploads.${this.user}`; }

  subscribe = (listener: () => void) => { this.listeners.add(listener); return () => { this.listeners.delete(listener); }; };
  getSnapshot = () => this.snapshot;
  onDone(listener: () => void) { this.doneListeners.add(listener); return () => { this.doneListeners.delete(listener); }; }

  open(user: string) {
    if (user === this.user) return;
    this.user = user;
    this.uploads = [];
    try {
      this.unfinished = JSON.parse(localStorage.getItem(this.storageKey) ?? '[]') as Unfinished[];
    } catch {
      this.unfinished = [];
    }
    this.changed();
  }

  close() {
    this.uploads.filter((u) => u.progress.state === 'uploading').forEach((u) => u.pause());
    this.uploads = [];
    this.unfinished = [];
    this.user = '';
    this.changed();
  }

  add(files: Iterable<File>, target: UploadTarget) {
    for (const file of files) this.uploads = [...this.uploads, new Upload(file, target, this.changed)];
    this.pump();
  }

  async continueWith(entry: Unfinished, file: File) {
    if (file.size !== entry.size) throw new Error(`Choose the original file “${entry.name}”.`);
    const session = await api.get<UploadSession>(`/uploads/${entry.id}`);
    this.unfinished = this.unfinished.filter((u) => u.id !== entry.id);
    this.uploads = [...this.uploads, new Upload(file, null, this.changed, session)];
    this.pump();
  }

  async forget(entry: Unfinished) {
    this.unfinished = this.unfinished.filter((u) => u.id !== entry.id);
    this.changed();
    await api.delete(`/uploads/${entry.id}`).catch(() => undefined);
  }

  resume(upload: Upload) {
    upload.progress = { ...upload.progress, state: 'waiting', error: undefined };
    this.pump();
  }

  clear() {
    this.uploads = this.uploads.filter((u) => !['done', 'cancelled'].includes(u.progress.state));
    this.changed();
  }

  private remove(upload: Upload) {
    this.uploads = this.uploads.filter((u) => u !== upload);
    this.changed();
  }

  private pump() {
    const running = this.uploads.filter((u) => u.progress.state === 'uploading' || u.progress.state === 'finishing').length;
    this.uploads.filter((u) => u.progress.state === 'waiting').slice(0, Math.max(0, PARALLEL_FILES - running)).forEach((upload) => {
      void upload.run().then(() => {
        if (upload.progress.state === 'done') {
          this.doneListeners.forEach((l) => l());
          setTimeout(() => this.remove(upload), 8000);
        }
        this.pump();
      });
    });
    this.changed();
  }

  private changed = () => {
    this.snapshot = { uploads: this.uploads, unfinished: this.unfinished };
    if (this.user) {
      const open = this.uploads.filter((u) => u.sessionId && !['done', 'cancelled'].includes(u.progress.state)).map((u) => ({ id: u.sessionId!, name: u.file.name, size: u.file.size }));
      localStorage.setItem(this.storageKey, JSON.stringify([...this.unfinished, ...open]));
    }
    this.listeners.forEach((l) => l());
  };
}

export const uploadManager = new UploadManager();
export const useUploads = () => useSyncExternalStore(uploadManager.subscribe, uploadManager.getSnapshot);
