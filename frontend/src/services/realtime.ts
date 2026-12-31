import { api } from './api';

export interface RealtimeMessage { type: string; payload: unknown }
type Listener = (message: RealtimeMessage) => void;

const PING_MS = 15_000;

/**
 * The WebSocket of this tab. It reconnects on its own with growing pauses; listeners get a
 * CONNECTED message each time, which is their cue to read the current state again.
 */
export class Realtime {
  private socket: WebSocket | null = null;
  private listeners = new Set<Listener>();
  private stopped = true;
  private attempts = 0;
  private lastMessage = 0;
  private timer: ReturnType<typeof setTimeout> | undefined;
  private ping: ReturnType<typeof setInterval> | undefined;

  start() {
    if (!this.stopped) return;
    this.stopped = false;
    void this.connect();
  }

  stop() {
    this.stopped = true;
    clearTimeout(this.timer);
    clearInterval(this.ping);
    this.socket?.close();
    this.socket = null;
  }

  listen(listener: Listener): () => void {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  }

  get connected() { return this.socket?.readyState === WebSocket.OPEN; }

  signal(type: string, callId: string, negotiation: number, payload: unknown): boolean {
    if (!this.connected) return false;
    this.socket!.send(JSON.stringify({ v: 1, type, callId, eventId: crypto.randomUUID(), negotiation, payload }));
    return true;
  }

  private emit(message: RealtimeMessage) { this.listeners.forEach((l) => l(message)); }

  private async connect() {
    try {
      const { ticket } = await api.post<{ ticket: string }>('/calls/socket-ticket');
      if (this.stopped) return;
      const socket = new WebSocket(`${location.protocol === 'https:' ? 'wss' : 'ws'}://${location.host}/ws?ticket=${ticket}`);
      this.socket = socket;
      socket.onopen = () => {
        this.attempts = 0;
        this.lastMessage = Date.now();
        clearInterval(this.ping);
        this.ping = setInterval(() => {
          // A network that vanished silently does not close the socket, but the answers stop.
          if (Date.now() - this.lastMessage > PING_MS * 2.5) socket.close();
          else if (socket.readyState === WebSocket.OPEN) socket.send('{"v":1,"type":"PING"}');
        }, PING_MS);
        this.emit({ type: 'CONNECTED', payload: null });
      };
      socket.onmessage = (event) => {
        this.lastMessage = Date.now();
        const message = JSON.parse(String(event.data)) as RealtimeMessage;
        if (message.type !== 'PONG') this.emit(message);
      };
      socket.onclose = () => {
        if (this.socket === socket) this.retry();
      };
    } catch {
      this.retry();
    }
  }

  private retry() {
    clearInterval(this.ping);
    this.socket = null;
    if (this.stopped) return;
    const wait = Math.min(30_000, 500 * 2 ** this.attempts++) * (0.8 + Math.random() * 0.4);
    clearTimeout(this.timer);
    this.timer = setTimeout(() => void this.connect(), wait);
  }
}

export const realtime = new Realtime();
