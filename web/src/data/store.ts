/**
 * AppStore: single source of truth for the web app. Holds in-memory state,
 * persists to IndexedDB, and re-runs the auto-playlist pipeline on every change
 * (tracks, rules, overrides, combined-playlist setting).
 */

import {
  DEFAULT_SETTINGS,
  HISTORY_LIMIT,
  MAX_AUTO_PLAYLISTS,
  REPEAT_ORDER,
  type AutoPlaylistRule,
  type HistoryEntry,
  type ManualPlaylist,
  type MediaKind,
  type Membership,
  type Override,
  type RepeatMode,
  type RuleMode,
  type Settings,
  UNKNOWN_LANGUAGE,
  type Track,
} from "../core/models.ts";
import { normalizeLanguage } from "../core/language.ts";
import {
  DURATION_BUCKETS,
  computeMemberships,
  createDefaultRules,
  normalizeRule,
  syncGeneratedRules,
} from "../core/rules.ts";
import { titleFromFilename, uid } from "../core/format.ts";
import { idbBulkDelete, idbDelete, idbGet, idbGetAll, idbPut, idbReplaceAll } from "./db.ts";
import {
  computeFileDedupeKey,
  extractFileMetadata,
  normalizeUrlKey,
  probeMediaDuration,
} from "./metadata.ts";

export interface ImportProgress {
  done: number;
  total: number;
  current: string;
}

export interface ImportSummary {
  added: number;
  duplicates: number;
  failed: number;
  addedIds: string[];
  errors: string[];
}

export interface AppState {
  loaded: boolean;
  loadError: string | null;
  tracks: Track[];
  playlists: ManualPlaylist[];
  rules: AutoPlaylistRule[];
  memberships: Record<string, Membership>;
  overrides: Override[];
  history: HistoryEntry[];
  settings: Settings;
  warnings: string[];
  importing: ImportProgress | null;
}

export type TrackPatch = Partial<
  Pick<Track, "title" | "artist" | "album" | "genre" | "year" | "durationSeconds" | "isLive" | "language">
>;

interface TrackFileRecord {
  id: string;
  blob: Blob;
}

interface MembershipRecord extends Membership {
  playlistId: string;
}

interface OverrideRecord extends Override {
  key: string;
}

interface SettingRecord {
  key: string;
  value: unknown;
}

export function overrideKey(playlistId: string, trackId: string): string {
  return `${playlistId}\u0001${trackId}`;
}

function clampVolume(value: unknown): number {
  const n = typeof value === "number" && Number.isFinite(value) ? value : DEFAULT_SETTINGS.volume;
  return Math.min(1, Math.max(0, n));
}

function sanitizeSettings(raw: Partial<Settings> | undefined): Settings {
  const repeat = REPEAT_ORDER.includes(raw?.repeat as RepeatMode) ? (raw!.repeat as RepeatMode) : DEFAULT_SETTINGS.repeat;
  return {
    combinedPlaylistsEnabled: raw?.combinedPlaylistsEnabled === true,
    shuffle: raw?.shuffle === true,
    repeat,
    volume: clampVolume(raw?.volume),
  };
}

const DURATION_ORDER = DURATION_BUCKETS.map((b) => b.id);

/** Canonical rule order: duration buckets → Unknown Language → languages → combined. */
function sortRules(rules: AutoPlaylistRule[]): AutoPlaylistRule[] {
  const rank = (rule: AutoPlaylistRule): [number, number, string] => {
    const bucketId = rule.durationBucketId ?? rule.id.replace(/^duration-/, "");
    const bucketRank = Math.max(0, DURATION_ORDER.indexOf(bucketId));
    if (rule.dimension === "duration") return [0, bucketRank, rule.id];
    if (rule.dimension === "language") {
      return [1, rule.language === UNKNOWN_LANGUAGE ? 0 : 1, rule.language ?? rule.id];
    }
    return [2, bucketRank, rule.language ?? rule.id];
  };
  return rules
    .map((rule, index) => ({ rule, index, key: rank(rule) }))
    .sort((a, b) => {
      for (let i = 0; i < 3; i++) {
        const ka = a.key[i]!;
        const kb = b.key[i]!;
        if (ka < kb) return -1;
        if (ka > kb) return 1;
      }
      return a.index - b.index;
    })
    .map((entry) => entry.rule);
}

function titleFromUrl(href: string): string {
  try {
    const url = new URL(href);
    const last = url.pathname.split("/").filter(Boolean).pop();
    if (!last) return url.hostname;
    const decoded = decodeURIComponent(last).replace(/\.[a-z0-9]{1,5}$/i, "").replace(/_/g, " ");
    return decoded.trim() || url.hostname;
  } catch {
    return "Remote track";
  }
}

export class AppStore {
  private state: AppState = {
    loaded: false,
    loadError: null,
    tracks: [],
    playlists: [],
    rules: [],
    memberships: {},
    overrides: [],
    history: [],
    settings: { ...DEFAULT_SETTINGS },
    warnings: [],
    importing: null,
  };
  private listeners = new Set<(state: AppState) => void>();
  private recomputeChain: Promise<void> = Promise.resolve();

  getState(): AppState {
    return this.state;
  }

  subscribe(listener: (state: AppState) => void): () => void {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  }

  private set(patch: Partial<AppState>): void {
    this.state = { ...this.state, ...patch };
    for (const listener of [...this.listeners]) listener(this.state);
  }

  // -------------------------------------------------------------------------
  // Initialization
  // -------------------------------------------------------------------------

  async init(): Promise<void> {
    try {
      const [trackRecs, playlistRecs, ruleRecs, overrideRecs, historyRecs, settingRecs] = await Promise.all([
        idbGetAll<Track>("tracks"),
        idbGetAll<ManualPlaylist>("playlists"),
        idbGetAll<AutoPlaylistRule>("rules"),
        idbGetAll<OverrideRecord>("overrides"),
        idbGetAll<HistoryEntry>("history"),
        idbGetAll<SettingRecord>("settings"),
      ]);

      const tracks = [...trackRecs].sort((a, b) => a.addedAt - b.addedAt || a.id.localeCompare(b.id));
      const playlists = [...playlistRecs].sort((a, b) => a.createdAt - b.createdAt);
      const rules = ruleRecs.map((r) => normalizeRule(r));
      const overrides: Override[] = overrideRecs.map(({ playlistId, trackId, mode }) => ({ playlistId, trackId, mode }));
      const history = [...historyRecs].sort((a, b) => b.playedAt - a.playedAt || (b.id ?? 0) - (a.id ?? 0)).slice(0, HISTORY_LIMIT);
      const settingsRecord = settingRecs.find((s) => s.key === "settings");
      const settings = sanitizeSettings((settingsRecord?.value ?? {}) as Partial<Settings>);

      this.state = { ...this.state, tracks, playlists, rules, overrides, history, settings };
      await this.recompute();
      this.set({ loaded: true });
    } catch (error) {
      this.set({
        loaded: true,
        loadError: error instanceof Error ? error.message : "Failed to open local storage (IndexedDB)",
      });
    }
  }

  // -------------------------------------------------------------------------
  // Auto-playlist pipeline
  // -------------------------------------------------------------------------

  private recompute(): Promise<void> {
    const run = () => this.doRecompute();
    this.recomputeChain = this.recomputeChain.then(run, run);
    return this.recomputeChain;
  }

  private async doRecompute(): Promise<void> {
    const now = Date.now();
    const { tracks, settings, overrides } = this.state;
    const existingRules = this.state.rules.length > 0 ? this.state.rules : createDefaultRules(now);

    const sync = syncGeneratedRules(tracks, existingRules, {
      combinedPlaylistsEnabled: settings.combinedPlaylistsEnabled,
      now,
      maxAutoPlaylists: MAX_AUTO_PLAYLISTS,
    });
    const orderedRules = sortRules(sync.rules);

    const ruleIds = new Set(orderedRules.map((r) => r.id));
    const trackIds = new Set(tracks.map((t) => t.id));
    const validOverrides = overrides.filter((o) => ruleIds.has(o.playlistId) && trackIds.has(o.trackId));
    const removedOverrideKeys = overrides
      .filter((o) => !(ruleIds.has(o.playlistId) && trackIds.has(o.trackId)))
      .map((o) => overrideKey(o.playlistId, o.trackId));

    const compute = computeMemberships(tracks, orderedRules, validOverrides, { now, maxAutoPlaylists: MAX_AUTO_PLAYLISTS });

    const rules = orderedRules.map((rule) =>
      compute.memberships[rule.id] ? { ...rule, lastComputed: now } : rule,
    );

    const membershipRecords: MembershipRecord[] = Object.entries(compute.memberships).map(([playlistId, m]) => ({
      playlistId,
      trackIds: m.trackIds,
      lastComputed: m.lastComputed,
    }));

    try {
      await idbReplaceAll("rules", rules);
      await idbReplaceAll("autoMembership", membershipRecords);
      if (removedOverrideKeys.length > 0) await idbBulkDelete("overrides", removedOverrideKeys);
    } catch (error) {
      console.error("Failed to persist auto playlists", error);
    }

    this.set({
      rules,
      overrides: validOverrides,
      memberships: compute.memberships,
      warnings: [...sync.warnings, ...compute.warnings],
    });
  }

  // -------------------------------------------------------------------------
  // Track library
  // -------------------------------------------------------------------------

  async addFiles(files: File[]): Promise<ImportSummary> {
    const summary: ImportSummary = { added: 0, duplicates: 0, failed: 0, addedIds: [], errors: [] };
    const total = files.length;
    const existingKeys = new Set(this.state.tracks.map((t) => t.dedupeKey));
    const newTracks: Track[] = [];

    for (let i = 0; i < total; i++) {
      const file = files[i]!;
      this.set({ importing: { done: i, total, current: file.name } });
      // Let the browser paint the progress indicator between files.
      await new Promise((resolve) => setTimeout(resolve, 0));
      try {
        const dedupeKey = await computeFileDedupeKey(file);
        if (existingKeys.has(dedupeKey)) {
          summary.duplicates++;
          continue;
        }
        const meta = await extractFileMetadata(file);
        const id = uid("t");
        const track: Track = {
          id,
          title: meta.title || titleFromFilename(file.name),
          artist: meta.artist || "Unknown Artist",
          album: meta.album,
          genre: meta.genre,
          year: meta.year,
          durationSeconds: meta.isLive ? null : meta.durationSeconds,
          isLive: meta.isLive,
          language: meta.language,
          favorite: false,
          dedupeKey,
          source: { type: "file", fileId: id },
          mimeType: meta.mimeType,
          mediaKind: meta.mediaKind,
          sizeBytes: file.size,
          coverDataUrl: meta.coverDataUrl,
          addedAt: Date.now(),
        };
        try {
          await idbPut("files", { id, blob: file } satisfies TrackFileRecord);
          await idbPut("tracks", track);
        } catch (error) {
          await idbDelete("files", id).catch(() => undefined);
          await idbDelete("tracks", id).catch(() => undefined);
          throw new Error("could not store the file (browser storage may be full)");
        }
        existingKeys.add(dedupeKey);
        newTracks.push(track);
        summary.added++;
        summary.addedIds.push(id);
      } catch (error) {
        summary.failed++;
        summary.errors.push(`${file.name}: ${error instanceof Error ? error.message : String(error)}`);
      }
    }

    this.set({ importing: null, tracks: [...this.state.tracks, ...newTracks] });
    if (newTracks.length > 0) await this.recompute();
    return summary;
  }

  async addUrlTrack(input: {
    url: string;
    title?: string;
    artist?: string;
    mediaKind: MediaKind;
  }): Promise<{ ok: boolean; reason?: "invalid" | "duplicate"; trackId?: string }> {
    const normalized = normalizeUrlKey(input.url);
    if (!normalized) return { ok: false, reason: "invalid" };
    const dedupeKey = `url:${normalized}`;
    if (this.state.tracks.some((t) => t.dedupeKey === dedupeKey)) return { ok: false, reason: "duplicate" };

    // Best-effort duration probe (may fail for offline/blocked URLs — user can still play/edit).
    const probe = await probeMediaDuration(normalized, 6000);
    const id = uid("t");
    const track: Track = {
      id,
      title: input.title?.trim() || titleFromUrl(normalized),
      artist: input.artist?.trim() || "Unknown Artist",
      album: "",
      genre: "",
      year: null,
      durationSeconds: probe.isLive ? null : probe.durationSeconds,
      isLive: probe.isLive,
      language: null,
      favorite: false,
      dedupeKey,
      source: { type: "url", url: normalized },
      mimeType: input.mediaKind === "video" ? "video/*" : "audio/*",
      mediaKind: input.mediaKind,
      sizeBytes: 0,
      coverDataUrl: null,
      addedAt: Date.now(),
    };
    await idbPut("tracks", track);
    this.set({ tracks: [...this.state.tracks, track] });
    await this.recompute();
    return { ok: true, trackId: id };
  }

  async updateTrack(id: string, patch: TrackPatch): Promise<void> {
    const current = this.state.tracks.find((t) => t.id === id);
    if (!current) return;
    const updated: Track = { ...current };
    if ("title" in patch) updated.title = (patch.title ?? "").trim() || current.title;
    if ("artist" in patch) updated.artist = (patch.artist ?? "").trim() || "Unknown Artist";
    if ("album" in patch) updated.album = (patch.album ?? "").trim();
    if ("genre" in patch) updated.genre = (patch.genre ?? "").trim();
    if ("year" in patch) {
      const y = typeof patch.year === "number" && Number.isFinite(patch.year) ? Math.trunc(patch.year) : null;
      updated.year = y !== null && y >= 1000 && y <= 9999 ? y : null;
    }
    if ("language" in patch) updated.language = normalizeLanguage(patch.language ?? null);
    if ("durationSeconds" in patch) {
      const d = patch.durationSeconds;
      updated.durationSeconds = typeof d === "number" && Number.isFinite(d) && d > 0 ? d : null;
    }
    if ("isLive" in patch) updated.isLive = patch.isLive === true;

    await idbPut("tracks", updated);
    this.set({ tracks: this.state.tracks.map((t) => (t.id === id ? updated : t)) });
    await this.recompute();
  }

  /** Called by the player once real media metadata is known (mainly for URL tracks). */
  async syncDurationFromPlayback(id: string, durationSeconds: number | null, isLive: boolean): Promise<void> {
    const current = this.state.tracks.find((t) => t.id === id);
    if (!current) return;
    const nextDuration = durationSeconds !== null && Number.isFinite(durationSeconds) && durationSeconds > 0 ? durationSeconds : null;
    const nextIsLive = isLive || (current.isLive && nextDuration === null);
    if (nextDuration === null && !nextIsLive) return;
    const durationChanged =
      nextDuration !== null &&
      (current.durationSeconds === null || Math.abs(current.durationSeconds - nextDuration) > Math.max(1, nextDuration * 0.01));
    const liveChanged = nextIsLive !== current.isLive;
    if (!durationChanged && !liveChanged) return;
    const updated: Track = {
      ...current,
      durationSeconds: nextDuration ?? (nextIsLive ? null : current.durationSeconds),
      isLive: nextIsLive,
    };
    await idbPut("tracks", updated);
    this.set({ tracks: this.state.tracks.map((t) => (t.id === id ? updated : t)) });
    await this.recompute();
  }

  async toggleFavorite(id: string): Promise<boolean> {
    const current = this.state.tracks.find((t) => t.id === id);
    if (!current) return false;
    const updated: Track = { ...current, favorite: !current.favorite };
    await idbPut("tracks", updated);
    this.set({ tracks: this.state.tracks.map((t) => (t.id === id ? updated : t)) });
    return updated.favorite;
  }

  async deleteTrack(id: string): Promise<void> {
    const track = this.state.tracks.find((t) => t.id === id);
    if (!track) return;

    await idbDelete("tracks", id);
    if (track.source.type === "file") await idbDelete("files", track.source.fileId).catch(() => undefined);

    const removedHistory = this.state.history.filter((h) => h.trackId === id);
    const historyKeys = removedHistory.map((h) => h.id).filter((k): k is number => typeof k === "number");
    if (historyKeys.length > 0) await idbBulkDelete("history", historyKeys);
    const history = this.state.history.filter((h) => h.trackId !== id);

    const overrideKeys = this.state.overrides.filter((o) => o.trackId === id).map((o) => overrideKey(o.playlistId, o.trackId));
    if (overrideKeys.length > 0) await idbBulkDelete("overrides", overrideKeys);
    const overrides = this.state.overrides.filter((o) => o.trackId !== id);

    const changedPlaylists: ManualPlaylist[] = [];
    const playlists = this.state.playlists.map((pl) => {
      if (!pl.trackIds.includes(id)) return pl;
      const updated = { ...pl, trackIds: pl.trackIds.filter((t) => t !== id), updatedAt: Date.now() };
      changedPlaylists.push(updated);
      return updated;
    });
    for (const pl of changedPlaylists) await idbPut("playlists", pl);

    this.set({ tracks: this.state.tracks.filter((t) => t.id !== id), history, overrides, playlists });
    await this.recompute();
  }

  async getFileBlob(fileId: string): Promise<Blob | null> {
    const rec = await idbGet<TrackFileRecord>("files", fileId);
    return rec?.blob ?? null;
  }

  /** Best-effort storage usage estimate (for the sidebar footer). */
  async getStorageEstimate(): Promise<{ usage: number; quota: number } | null> {
    if (typeof navigator === "undefined" || !navigator.storage?.estimate) return null;
    try {
      const est = await navigator.storage.estimate();
      return { usage: est.usage ?? 0, quota: est.quota ?? 0 };
    } catch {
      return null;
    }
  }

  // -------------------------------------------------------------------------
  // Manual playlists
  // -------------------------------------------------------------------------

  async createPlaylist(name: string): Promise<ManualPlaylist | null> {
    const trimmed = name.trim();
    if (!trimmed) return null;
    const now = Date.now();
    const playlist: ManualPlaylist = { id: uid("pl"), name: trimmed, trackIds: [], createdAt: now, updatedAt: now };
    await idbPut("playlists", playlist);
    this.set({ playlists: [...this.state.playlists, playlist] });
    return playlist;
  }

  private async savePlaylist(playlist: ManualPlaylist): Promise<void> {
    await idbPut("playlists", playlist);
    this.set({ playlists: this.state.playlists.map((p) => (p.id === playlist.id ? playlist : p)) });
  }

  private getPlaylist(id: string): ManualPlaylist | undefined {
    return this.state.playlists.find((p) => p.id === id);
  }

  async renamePlaylist(id: string, name: string): Promise<void> {
    const playlist = this.getPlaylist(id);
    const trimmed = name.trim();
    if (!playlist || !trimmed) return;
    await this.savePlaylist({ ...playlist, name: trimmed, updatedAt: Date.now() });
  }

  async deletePlaylist(id: string): Promise<void> {
    if (!this.getPlaylist(id)) return;
    await idbDelete("playlists", id);
    this.set({ playlists: this.state.playlists.filter((p) => p.id !== id) });
  }

  async addToPlaylist(playlistId: string, trackIds: string[]): Promise<number> {
    const playlist = this.getPlaylist(playlistId);
    if (!playlist) return 0;
    const libraryIds = new Set(this.state.tracks.map((t) => t.id));
    const existing = new Set(playlist.trackIds);
    const additions: string[] = [];
    for (const id of trackIds) {
      if (!libraryIds.has(id) || existing.has(id)) continue;
      existing.add(id);
      additions.push(id);
    }
    if (additions.length === 0) return 0;
    await this.savePlaylist({ ...playlist, trackIds: [...playlist.trackIds, ...additions], updatedAt: Date.now() });
    return additions.length;
  }

  async removeFromPlaylist(playlistId: string, trackId: string): Promise<void> {
    const playlist = this.getPlaylist(playlistId);
    if (!playlist || !playlist.trackIds.includes(trackId)) return;
    await this.savePlaylist({ ...playlist, trackIds: playlist.trackIds.filter((id) => id !== trackId), updatedAt: Date.now() });
  }

  /** Move a track by `delta` positions (-1 = up, +1 = down) within a manual playlist. */
  async movePlaylistTrack(playlistId: string, trackId: string, delta: number): Promise<void> {
    const playlist = this.getPlaylist(playlistId);
    if (!playlist) return;
    const from = playlist.trackIds.indexOf(trackId);
    const to = from + delta;
    if (from === -1 || to < 0 || to >= playlist.trackIds.length) return;
    const trackIds = [...playlist.trackIds];
    const [moved] = trackIds.splice(from, 1);
    trackIds.splice(to, 0, moved!);
    await this.savePlaylist({ ...playlist, trackIds, updatedAt: Date.now() });
  }

  // -------------------------------------------------------------------------
  // Auto-playlist rules and overrides ("pins")
  // -------------------------------------------------------------------------

  async setRuleEnabled(ruleId: string, enabled: boolean): Promise<void> {
    if (!this.state.rules.some((r) => r.id === ruleId)) return;
    this.set({ rules: this.state.rules.map((r) => (r.id === ruleId ? { ...r, enabled } : r)) });
    await this.recompute();
  }

  async setCombinedPlaylists(enabled: boolean): Promise<void> {
    if (this.state.settings.combinedPlaylistsEnabled === enabled) return;
    await this.saveSettings({ ...this.state.settings, combinedPlaylistsEnabled: enabled });
    await this.recompute();
  }

  async setOverride(playlistId: string, trackId: string, mode: RuleMode): Promise<void> {
    if (!this.state.rules.some((r) => r.id === playlistId)) return;
    if (!this.state.tracks.some((t) => t.id === trackId)) return;
    const record: OverrideRecord = { key: overrideKey(playlistId, trackId), playlistId, trackId, mode };
    await idbPut("overrides", record);
    const overrides = [
      ...this.state.overrides.filter((o) => !(o.playlistId === playlistId && o.trackId === trackId)),
      { playlistId, trackId, mode },
    ];
    this.set({ overrides });
    await this.recompute();
  }

  async removeOverride(playlistId: string, trackId: string): Promise<void> {
    const key = overrideKey(playlistId, trackId);
    await idbDelete("overrides", key);
    this.set({
      overrides: this.state.overrides.filter((o) => !(o.playlistId === playlistId && o.trackId === trackId)),
    });
    await this.recompute();
  }

  // -------------------------------------------------------------------------
  // History
  // -------------------------------------------------------------------------

  async recordPlay(trackId: string, at: number = Date.now()): Promise<void> {
    if (!this.state.tracks.some((t) => t.id === trackId)) return;
    const latest = this.state.history[0];
    if (latest && latest.trackId === trackId && typeof latest.id === "number") {
      const updated: HistoryEntry = { ...latest, playedAt: at };
      await idbPut("history", updated);
      this.set({ history: [updated, ...this.state.history.slice(1)] });
      return;
    }
    const entry: HistoryEntry = { trackId, playedAt: at };
    const key = await idbPut("history", entry);
    let history: HistoryEntry[] = [{ ...entry, id: Number(key) }, ...this.state.history];
    if (history.length > HISTORY_LIMIT) {
      const excess = history.slice(HISTORY_LIMIT);
      const keys = excess.map((e) => e.id).filter((k): k is number => typeof k === "number");
      if (keys.length > 0) await idbBulkDelete("history", keys);
      history = history.slice(0, HISTORY_LIMIT);
    }
    this.set({ history });
  }

  async clearHistory(): Promise<void> {
    await idbReplaceAll("history", []);
    this.set({ history: [] });
  }

  // -------------------------------------------------------------------------
  // Settings
  // -------------------------------------------------------------------------

  private settingsWriteChain: Promise<void> = Promise.resolve();

  /**
   * Updates settings in memory immediately (so rapid successive changes compose
   * correctly) and serializes IndexedDB writes so the last change always wins.
   * Does not notify subscribers; callers decide whether a UI re-render is needed.
   */
  private persistSettings(settings: Settings): Promise<void> {
    this.state = { ...this.state, settings };
    const write = async (): Promise<void> => {
      await idbPut("settings", { key: "settings", value: settings } satisfies SettingRecord);
    };
    this.settingsWriteChain = this.settingsWriteChain.then(write, write);
    return this.settingsWriteChain;
  }

  private async saveSettings(settings: Settings): Promise<void> {
    await this.persistSettings(settings);
    this.set({ settings });
  }

  /** Update playback preferences (volume, shuffle, repeat). Persists to IndexedDB. */
  async updatePlaybackSettings(patch: Partial<Pick<Settings, "shuffle" | "repeat" | "volume">>): Promise<void> {
    const next = sanitizeSettings({ ...this.state.settings, ...patch });
    await this.persistSettings(next);
  }
}
