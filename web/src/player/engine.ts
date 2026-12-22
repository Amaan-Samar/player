/**
 * Playback engine for the web app. Wraps a single HTML <video> element (used for
 * both audio and video), combines the pure queue logic with the AppStore, and
 * integrates with the Media Session API for hardware/lock-screen controls.
 */

import { clamp } from "../core/format.ts";
import { REPEAT_ORDER, type RepeatMode, type Track } from "../core/models.ts";
import {
  EMPTY_QUEUE,
  activeOrder,
  createQueue,
  nextTrack,
  previousTrack,
  removeTrackFromQueue,
  withCurrent,
  withRepeat,
  withShuffle,
  type QueueState,
} from "../core/queue.ts";
import type { AppState, AppStore } from "../data/store.ts";

export interface PlayerSnapshot {
  currentTrackId: string | null;
  queueIds: string[];
  playing: boolean;
  loading: boolean;
  /** Seconds. */
  position: number;
  /** Seconds, null when unknown or live. */
  duration: number | null;
  buffered: number;
  volume: number;
  muted: boolean;
  shuffle: boolean;
  repeat: RepeatMode;
  error: string | null;
  hasNext: boolean;
  hasPrevious: boolean;
}

type PlayerListener = (snapshot: PlayerSnapshot) => void;

function describeMediaError(error: MediaError | null): string {
  switch (error?.code) {
    case MediaError.MEDIA_ERR_ABORTED:
      return "Playback was aborted.";
    case MediaError.MEDIA_ERR_NETWORK:
      return "A network error interrupted loading. Check the URL or your connection.";
    case MediaError.MEDIA_ERR_DECODE:
      return "This file could not be decoded (it may be corrupt).";
    case MediaError.MEDIA_ERR_SRC_NOT_SUPPORTED:
      return "This format or URL is not supported by your browser.";
    default:
      return "Playback failed.";
  }
}

export class PlayerEngine {
  private readonly store: AppStore;
  private readonly media: HTMLVideoElement;
  private readonly listeners = new Set<PlayerListener>();
  private readonly objectUrls = new Map<string, string>();

  private queue: QueueState = { ...EMPTY_QUEUE };
  private currentTrackId: string | null = null;
  private playing = false;
  private loading = false;
  private position = 0;
  private duration: number | null = null;
  private buffered = 0;
  private error: string | null = null;
  private lastRecordedTrackId: string | null = null;
  private loadToken = 0;

  constructor(store: AppStore, media: HTMLVideoElement) {
    this.store = store;
    this.media = media;
    this.queue = { ...EMPTY_QUEUE, shuffle: store.getState().settings.shuffle, repeat: store.getState().settings.repeat };
    media.volume = clamp(store.getState().settings.volume, 0, 1);
    media.preload = "metadata";
    media.setAttribute("playsinline", "");
    media.setAttribute("webkit-playsinline", "");

    this.bindMediaEvents();
    this.bindMediaSession();
    store.subscribe((state) => this.onStoreChange(state));
  }

  // -------------------------------------------------------------------------
  // Subscriptions / snapshot
  // -------------------------------------------------------------------------

  subscribe(listener: PlayerListener): () => void {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  }

  private emit(): void {
    const snapshot = this.getSnapshot();
    for (const listener of [...this.listeners]) listener(snapshot);
  }

  getSnapshot(): PlayerSnapshot {
    const order = activeOrder(this.queue);
    return {
      currentTrackId: this.currentTrackId,
      queueIds: order,
      playing: this.playing,
      loading: this.loading,
      position: this.position,
      duration: this.duration,
      buffered: this.buffered,
      volume: this.media.volume,
      muted: this.media.muted,
      shuffle: this.queue.shuffle,
      repeat: this.queue.repeat,
      error: this.error,
      hasNext: nextTrack(this.queue, false).type === "play",
      hasPrevious: this.currentTrackId !== null,
    };
  }

  private trackById(id: string | null): Track | undefined {
    if (!id) return undefined;
    return this.store.getState().tracks.find((t) => t.id === id);
  }

  private onStoreChange(state: AppState): void {
    // Drop queue entries for tracks that were deleted from the library.
    const ids = new Set(state.tracks.map((t) => t.id));
    const removedIds = [...this.queue.order, ...(this.queue.shuffledOrder ?? [])].filter((id) => !ids.has(id));
    if (removedIds.length > 0) {
      let queue = this.queue;
      for (const id of new Set(removedIds)) {
        queue = removeTrackFromQueue(queue, id);
        const url = this.objectUrls.get(id);
        if (url) {
          URL.revokeObjectURL(url);
          this.objectUrls.delete(id);
        }
      }
      const currentGone = this.currentTrackId !== null && !ids.has(this.currentTrackId);
      this.queue = queue;
      if (currentGone) this.stopInternal();
      this.emit();
    } else if (this.currentTrackId) {
      // Metadata edits (title/favorite/cover) should refresh dependent UI.
      this.emit();
    }
  }

  // -------------------------------------------------------------------------
  // Queue control
  // -------------------------------------------------------------------------

  /** Play a track from a list (e.g. clicking a row). Uses the current shuffle/repeat settings. */
  async playFromList(ids: string[], trackId: string): Promise<void> {
    const valid = ids.filter((id) => this.trackById(id));
    if (valid.length === 0) return;
    const startIndex = Math.max(0, valid.indexOf(trackId));
    const settings = this.store.getState().settings;
    this.queue = createQueue(valid, startIndex, { shuffle: settings.shuffle, repeat: this.queue.repeat });
    await this.startTrack(this.queue.currentId);
  }

  /** Play a whole list from the top (or shuffled from a random track when `shuffle` is true). */
  async playAll(ids: string[], options: { shuffle?: boolean } = {}): Promise<void> {
    const valid = ids.filter((id) => this.trackById(id));
    if (valid.length === 0) return;
    const settings = this.store.getState().settings;
    if (options.shuffle) {
      const start = Math.floor(Math.random() * valid.length);
      this.queue = createQueue(valid, start, { shuffle: true, repeat: this.queue.repeat });
      void this.store.updatePlaybackSettings({ shuffle: true });
    } else {
      this.queue = createQueue(valid, 0, { shuffle: settings.shuffle, repeat: this.queue.repeat });
    }
    await this.startTrack(this.queue.currentId);
  }

  /** Play (or pause) the current track. If nothing is loaded yet, starts the queue. */
  async togglePlay(): Promise<void> {
    if (!this.currentTrackId) {
      if (this.queue.order.length > 0) await this.startTrack(activeOrder(this.queue)[0] ?? null);
      return;
    }
    if (this.media.paused) {
      if (this.media.ended || (this.duration !== null && this.media.currentTime >= this.duration - 0.05)) {
        await this.startTrack(this.currentTrackId);
        return;
      }
      try {
        await this.media.play();
      } catch (error) {
        if ((error as DOMException)?.name !== "AbortError") {
          this.error = "The browser blocked playback — press play again to start.";
          this.emit();
        }
      }
    } else {
      this.media.pause();
    }
  }

  pause(): void {
    this.media.pause();
  }

  async next(): Promise<void> {
    const decision = nextTrack(this.queue, false);
    if (decision.type === "play") {
      this.queue = withCurrent(this.queue, decision.trackId);
      await this.startTrack(decision.trackId);
    }
  }

  async previous(): Promise<void> {
    const decision = previousTrack(this.queue);
    if (decision.type === "play") {
      this.queue = withCurrent(this.queue, decision.trackId);
      await this.startTrack(decision.trackId);
    } else if (this.currentTrackId) {
      this.seek(0);
    }
  }

  seek(seconds: number): void {
    const max = this.duration ?? (Number.isFinite(this.media.duration) ? this.media.duration : 0);
    const target = clamp(seconds, 0, Math.max(0, max));
    if (this.currentTrackId && Number.isFinite(target)) {
      try {
        this.media.currentTime = target;
      } catch {
        /* seeking may fail before metadata is loaded */
      }
      this.position = target;
      this.updatePositionState();
      this.emit();
    }
  }

  seekBy(delta: number): void {
    this.seek((this.media.currentTime || this.position) + delta);
  }

  setVolume(value: number): void {
    const volume = clamp(value, 0, 1);
    this.media.volume = volume;
    if (volume > 0 && this.media.muted) this.media.muted = false;
    void this.store.updatePlaybackSettings({ volume });
    this.emit();
  }

  toggleMute(): void {
    this.media.muted = !this.media.muted;
    this.emit();
  }

  toggleShuffle(): void {
    this.queue = withShuffle(this.queue, !this.queue.shuffle);
    void this.store.updatePlaybackSettings({ shuffle: this.queue.shuffle });
    this.emit();
  }

  cycleRepeat(): void {
    const idx = REPEAT_ORDER.indexOf(this.queue.repeat);
    const repeat = REPEAT_ORDER[(idx + 1) % REPEAT_ORDER.length]!;
    this.queue = withRepeat(this.queue, repeat);
    void this.store.updatePlaybackSettings({ repeat });
    this.emit();
  }

  /** Remove the current track from the queue and stop (used by "remove from queue" if needed). */
  stop(): void {
    this.stopInternal();
    this.emit();
  }

  // -------------------------------------------------------------------------
  // Internal loading
  // -------------------------------------------------------------------------

  private async resolveSource(track: Track): Promise<string | null> {
    if (track.source.type === "url") return track.source.url;
    const cached = this.objectUrls.get(track.id);
    if (cached) return cached;
    try {
      const blob = await this.store.getFileBlob(track.source.fileId);
      if (!blob) return null;
      const url = URL.createObjectURL(blob);
      this.objectUrls.set(track.id, url);
      return url;
    } catch {
      return null;
    }
  }

  private async startTrack(trackId: string | null): Promise<void> {
    const token = ++this.loadToken;
    if (!trackId) {
      this.stopInternal();
      this.emit();
      return;
    }
    const track = this.trackById(trackId);
    if (!track) {
      this.stopInternal();
      this.emit();
      return;
    }

    this.queue = withCurrent(this.queue, trackId);
    this.currentTrackId = trackId;
    this.error = null;
    this.loading = true;
    this.playing = false;
    this.position = 0;
    this.duration = track.isLive ? null : track.durationSeconds;
    this.buffered = 0;
    this.emit();

    const src = await this.resolveSource(track);
    if (token !== this.loadToken) return; // a newer track was requested meanwhile
    if (!src) {
      this.loading = false;
      this.error = "Could not load this track's file from browser storage.";
      this.emit();
      return;
    }

    this.media.src = src;
    this.updateMediaSession(track);
    try {
      await this.media.play();
    } catch (error) {
      if (token !== this.loadToken) return;
      const name = (error as DOMException)?.name;
      if (name !== "AbortError") {
        this.loading = false;
        this.playing = false;
        this.error = "The browser blocked playback — press play to start.";
        this.emit();
      }
    }
  }

  private stopInternal(): void {
    this.loadToken++;
    this.media.pause();
    this.media.removeAttribute("src");
    try {
      this.media.load();
    } catch {
      /* ignore */
    }
    this.currentTrackId = null;
    this.queue = { ...this.queue, currentId: null };
    this.playing = false;
    this.loading = false;
    this.position = 0;
    this.duration = null;
    this.buffered = 0;
    this.error = null;
    this.lastRecordedTrackId = null;
    this.updateMediaSession(null);
  }

  // -------------------------------------------------------------------------
  // Media element events
  // -------------------------------------------------------------------------

  private bindMediaEvents(): void {
    const media = this.media;

    media.addEventListener("play", () => {
      this.playing = true;
      this.emit();
    });

    media.addEventListener("pause", () => {
      this.playing = false;
      this.loading = false;
      this.emit();
    });

    media.addEventListener("playing", () => {
      this.playing = true;
      this.loading = false;
      this.error = null;
      const trackId = this.currentTrackId;
      if (trackId && this.lastRecordedTrackId !== trackId) {
        this.lastRecordedTrackId = trackId;
        void this.store.recordPlay(trackId);
      }
      this.updatePositionState();
      this.emit();
    });

    media.addEventListener("waiting", () => {
      this.loading = true;
      this.emit();
    });

    media.addEventListener("canplay", () => {
      if (this.loading) {
        this.loading = false;
        this.emit();
      }
    });

    media.addEventListener("timeupdate", () => {
      this.position = Number.isFinite(media.currentTime) ? media.currentTime : 0;
      this.emit();
    });

    const onDurationKnown = (): void => {
      const d = media.duration;
      const trackId = this.currentTrackId;
      if (!trackId) return;
      if (d === Number.POSITIVE_INFINITY) {
        this.duration = null;
        void this.store.syncDurationFromPlayback(trackId, null, true);
      } else if (Number.isFinite(d) && d > 0) {
        this.duration = d;
        void this.store.syncDurationFromPlayback(trackId, d, false);
      }
      this.updatePositionState();
      this.emit();
    };
    media.addEventListener("loadedmetadata", onDurationKnown);
    media.addEventListener("durationchange", onDurationKnown);

    media.addEventListener("progress", () => {
      try {
        const d = Number.isFinite(media.duration) && media.duration > 0 ? media.duration : null;
        if (d && media.buffered.length > 0) {
          this.buffered = clamp(media.buffered.end(media.buffered.length - 1) / d, 0, 1);
          this.emit();
        }
      } catch {
        /* ignore */
      }
    });

    media.addEventListener("ended", () => {
      void this.handleEnded();
    });

    media.addEventListener("error", () => {
      if (!this.currentTrackId) return;
      this.loading = false;
      this.playing = false;
      this.error = describeMediaError(media.error);
      this.emit();
    });

    media.addEventListener("volumechange", () => {
      this.emit();
    });
  }

  private async handleEnded(): Promise<void> {
    const decision = nextTrack(this.queue, true);
    if (decision.type === "play") {
      const sameTrack = decision.trackId === this.currentTrackId;
      this.queue = withCurrent(this.queue, decision.trackId);
      if (sameTrack) {
        // repeat-one: replay without a full reload
        try {
          this.media.currentTime = 0;
          await this.media.play();
        } catch {
          await this.startTrack(decision.trackId);
        }
      } else {
        await this.startTrack(decision.trackId);
      }
    } else {
      this.playing = false;
      this.emit();
    }
  }

  // -------------------------------------------------------------------------
  // Media Session API (hardware keys, notification, lock screen on mobile browsers)
  // -------------------------------------------------------------------------

  private bindMediaSession(): void {
    if (typeof navigator === "undefined" || !("mediaSession" in navigator)) return;
    const ms = navigator.mediaSession;
    const set = (action: MediaSessionAction, handler: MediaSessionActionHandler | null): void => {
      try {
        ms.setActionHandler(action, handler);
      } catch {
        /* action not supported by this browser */
      }
    };
    set("play", () => void this.togglePlay());
    set("pause", () => this.pause());
    set("stop", () => this.stop());
    set("previoustrack", () => void this.previous());
    set("nexttrack", () => void this.next());
    set("seekbackward", (details) => this.seekBy(-(details.seekOffset ?? 10)));
    set("seekforward", (details) => this.seekBy(details.seekOffset ?? 10));
    set("seekto", (details) => {
      if (typeof details.seekTime === "number") this.seek(details.seekTime);
    });
  }

  private updateMediaSession(track: Track | null): void {
    if (typeof navigator === "undefined" || !("mediaSession" in navigator)) return;
    const ms = navigator.mediaSession;
    if (!track) {
      ms.metadata = null;
      ms.playbackState = "none";
      return;
    }
    try {
      ms.metadata = new MediaMetadata({
        title: track.title,
        artist: track.artist,
        album: track.album || undefined,
        artwork: track.coverDataUrl ? [{ src: track.coverDataUrl, sizes: "512x512" }] : [],
      });
    } catch {
      /* MediaMetadata may be unavailable */
    }
    this.updatePositionState();
  }

  private updatePositionState(): void {
    if (typeof navigator === "undefined" || !("mediaSession" in navigator)) return;
    const ms = navigator.mediaSession;
    if (!this.currentTrackId || this.duration === null || !Number.isFinite(this.duration) || this.duration <= 0) {
      try {
        ms.setPositionState?.();
      } catch {
        /* ignore */
      }
      return;
    }
    try {
      const position = clamp(this.media.currentTime || 0, 0, this.duration);
      ms.setPositionState({ duration: this.duration, playbackRate: this.media.playbackRate || 1, position });
      ms.playbackState = this.media.paused ? "paused" : "playing";
    } catch {
      /* ignore invalid state transitions */
    }
  }
}
