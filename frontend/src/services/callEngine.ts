import type { Call } from '../types';
import { api } from './api';
import { realtime } from './realtime';

interface Signal { callId: string; eventId: string; negotiation: number; data: { sdp?: string; candidate?: RTCIceCandidateInit } }

/** Camera and microphone, or only the microphone if there is no camera. */
export async function openMedia(): Promise<MediaStream> {
  try {
    return await navigator.mediaDevices.getUserMedia({ audio: true, video: { width: { ideal: 1280 }, height: { ideal: 720 } } });
  } catch (error) {
    if (error instanceof DOMException && (error.name === 'NotAllowedError' || error.name === 'SecurityError')) {
      throw new Error('Allow access to the camera and microphone in your browser, then try again.');
    }
    try {
      return await navigator.mediaDevices.getUserMedia({ audio: true });
    } catch {
      throw new Error('No camera or microphone was found, or another program is using it.');
    }
  }
}

/**
 * The media connection of one call. The caller always makes the offers, also when the connection
 * has to be repaired, so the two sides never negotiate against each other. Each offer has a new
 * number; signals that belong to an older one are dropped.
 */
export class CallEngine {
  private pc: RTCPeerConnection | null = null;
  private negotiation = 0;
  private early: RTCIceCandidateInit[] = [];
  private seen = new Set<string>();
  private work: Promise<void> = Promise.resolve();
  private closed = false;
  private readonly unlisten: () => void;
  readonly remote = new MediaStream();

  constructor(private readonly call: Call, private readonly isCaller: boolean, readonly local: MediaStream, private readonly onRemote: () => void) {
    // Listening starts at once: the first offer can arrive while the connection is still being set up.
    this.unlisten = realtime.listen(({ type, payload }) => {
      if (type !== 'SDP_OFFER' && type !== 'SDP_ANSWER' && type !== 'ICE_CANDIDATE') return;
      const signal = payload as Signal;
      if (signal.callId !== call.id || this.seen.has(signal.eventId)) return;
      this.seen.add(signal.eventId);
      this.enqueue(() => this.receive(type, signal));
    });
    this.enqueue(() => this.setUp());
  }

  /** Signals are handled one after the other, in the order in which they arrive. */
  private enqueue(step: () => Promise<void>) {
    this.work = this.work.then(async () => { if (!this.closed) await step(); }).catch((error: unknown) => console.warn('Call signal failed', error));
  }

  private async setUp() {
    const servers = await api.get<RTCIceServer[]>('/calls/ice-servers');
    const relayOnly = localStorage.getItem('collab.forceRelay') === '1';
    const pc = new RTCPeerConnection({
      iceServers: servers.map((s) => (s.username ? s : { urls: s.urls })),
      iceTransportPolicy: relayOnly ? 'relay' : 'all',
    });
    this.pc = pc;
    this.local.getTracks().forEach((track) => pc.addTrack(track, this.local));
    if (this.isCaller && this.local.getVideoTracks().length === 0) pc.addTransceiver('video', { direction: 'recvonly' });
    pc.ontrack = ({ track }) => { this.remote.addTrack(track); this.onRemote(); };
    pc.onicecandidate = ({ candidate }) => { if (candidate) realtime.signal('ICE_CANDIDATE', this.call.id, this.negotiation, { candidate: candidate.toJSON() }); };
    pc.onconnectionstatechange = () => this.report();
    if (this.isCaller) await this.offer(false);
  }

  /** Tells the server whether media flows. Also called after the WebSocket was reconnected. */
  report() {
    const state = this.pc?.connectionState;
    if (state === 'connected') realtime.signal('CONNECTION_STATE', this.call.id, this.negotiation, { connected: true });
    else if (state === 'disconnected' || state === 'failed') realtime.signal('CONNECTION_STATE', this.call.id, this.negotiation, { connected: false });
  }

  /** The server says the connection is broken: the caller starts a new negotiation. */
  repair() {
    if (this.isCaller) {
      this.enqueue(async () => {
        if (this.pc?.connectionState === 'connected') this.report();
        else await this.offer(true);
      });
    }
  }

  private async offer(restart: boolean) {
    const pc = this.pc!;
    if (pc.signalingState === 'have-local-offer') await pc.setLocalDescription({ type: 'rollback' });
    this.negotiation++;
    this.early = [];
    await pc.setLocalDescription(await pc.createOffer({ iceRestart: restart }));
    realtime.signal('SDP_OFFER', this.call.id, this.negotiation, { sdp: pc.localDescription!.sdp });
  }

  private async receive(type: string, signal: Signal) {
    const pc = this.pc;
    if (!pc) return;
    if (type === 'SDP_OFFER' && !this.isCaller && signal.negotiation > this.negotiation) {
      this.negotiation = signal.negotiation;
      await pc.setRemoteDescription({ type: 'offer', sdp: signal.data.sdp! });
      await pc.setLocalDescription(await pc.createAnswer());
      realtime.signal('SDP_ANSWER', this.call.id, this.negotiation, { sdp: pc.localDescription!.sdp });
    } else if (type === 'SDP_ANSWER' && this.isCaller && signal.negotiation === this.negotiation && pc.signalingState === 'have-local-offer') {
      await pc.setRemoteDescription({ type: 'answer', sdp: signal.data.sdp! });
      for (const candidate of this.early.splice(0)) await pc.addIceCandidate(candidate);
    } else if (type === 'ICE_CANDIDATE' && signal.negotiation === this.negotiation && signal.data.candidate) {
      // Candidates may overtake the answer; they are kept until it is there.
      if (pc.signalingState === 'have-local-offer') this.early.push(signal.data.candidate);
      else await pc.addIceCandidate(signal.data.candidate);
    }
  }

  /** Which kind of path the media takes, for the relay test and the call screen. */
  async path(): Promise<'direct' | 'relay' | null> {
    const stats = await this.pc?.getStats();
    if (!stats) return null;
    let result: 'direct' | 'relay' | null = null;
    stats.forEach((entry: { type: string; state?: string; nominated?: boolean; localCandidateId?: string }) => {
      if (entry.type === 'candidate-pair' && entry.state === 'succeeded' && entry.nominated) {
        const local = stats.get(entry.localCandidateId!) as { candidateType?: string } | undefined;
        result = local?.candidateType === 'relay' ? 'relay' : 'direct';
      }
    });
    return result;
  }

  /** Releases everything; the camera light goes out. */
  close() {
    this.closed = true;
    this.unlisten();
    this.pc?.close();
    this.local.getTracks().forEach((t) => t.stop());
  }
}
