/**
 * Web UI (vanilla TypeScript). Renders views from AppState + PlayerSnapshot,
 * uses event delegation for all interactions, and targeted DOM updates for the
 * player bar / Now Playing overlay so time updates never re-render the views.
 */

import { formatBytes, formatDurationLong, formatRelativeTime, formatTime } from "../core/format.ts";
import { languageDisplayName, languageLabel, languageSuggestions } from "../core/language.ts";
import type {
  AutoPlaylistRule,
  Dimension,
  ManualPlaylist,
  MediaKind,
  Membership,
  RepeatMode,
  Track,
} from "../core/models.ts";
import { DURATION_BUCKETS, describeCondition, usableDuration } from "../core/rules.ts";
import type { AppState, AppStore } from "../data/store.ts";
import type { PlayerEngine, PlayerSnapshot } from "../player/engine.ts";
import { byId, closeModal, esc, isModalOpen, modalHeader, openModal, toast, withFocusPreserved } from "./dom.ts";
import { icon, type IconName } from "./icons.ts";

// ---------------------------------------------------------------------------
// Routing
// ---------------------------------------------------------------------------

type Route =
  | { name: "library" }
  | { name: "playlists" }
  | { name: "playlist"; id: string }
  | { name: "favorites" }
  | { name: "history" }
  | { name: "rules" };

function parseRoute(hash: string): Route {
  const clean = hash.replace(/^#\/?/, "");
  const [name, ...rest] = clean.split("/");
  switch (name) {
    case "playlists":
      return { name: "playlists" };
    case "playlist":
      return rest.length > 0 ? { name: "playlist", id: decodeURIComponent(rest.join("/")) } : { name: "playlists" };
    case "favorites":
      return { name: "favorites" };
    case "history":
      return { name: "history" };
    case "rules":
      return { name: "rules" };
    default:
      return { name: "library" };
  }
}

const playlistHash = (id: string): string => `#/playlist/${encodeURIComponent(id)}`;

// ---------------------------------------------------------------------------
// Small presentational helpers
// ---------------------------------------------------------------------------

const DIMENSION_ICON: Record<Dimension, IconName> = {
  duration: "history",
  language: "globe",
  combined: "sparkles",
};

const REPEAT_LABEL: Record<RepeatMode, string> = {
  off: "Repeat: off",
  all: "Repeat: all",
  one: "Repeat: one",
};

function hueFor(track: Track): number {
  const text = `${track.title}|${track.artist}`;
  let hash = 0;
  for (let i = 0; i < text.length; i++) hash = (hash * 31 + text.charCodeAt(i)) >>> 0;
  return hash % 360;
}

function coverHtml(track: Track | undefined, extraClass = ""): string {
  if (!track) {
    return `<span class="cover cover-placeholder ${extraClass}">${icon("music", 18)}</span>`;
  }
  if (track.coverDataUrl) {
    return `<img class="cover ${extraClass}" src="${esc(track.coverDataUrl)}" alt="" loading="lazy" draggable="false">`;
  }
  const hue = hueFor(track);
  return `<span class="cover cover-placeholder ${extraClass}" style="--h:${hue}">${icon(track.mediaKind === "video" ? "video" : "music", 18)}</span>`;
}

function kindBadges(track: Track): string {
  let html = "";
  if (track.mediaKind === "video") {
    html += `<span class="badge badge-kind" title="Video">${icon("video", 12)} Video</span>`;
  }
  if (track.isLive) html += `<span class="badge badge-live" title="Live stream">LIVE</span>`;
  return html;
}

function langBadge(track: Track): string {
  const known = track.language !== null;
  return `<span class="badge badge-lang ${known ? "" : "badge-muted"}" title="Language: ${esc(languageLabel(track.language))}">${esc(languageLabel(track.language))}</span>`;
}

function favButton(track: Track, extraClass = ""): string {
  const label = track.favorite ? "Remove from favorites" : "Add to favorites";
  return `<button type="button" class="icon-btn fav ${extraClass} ${track.favorite ? "active" : ""}" data-action="toggle-fav" data-id="${esc(track.id)}" title="${label}" aria-label="${label}" aria-pressed="${track.favorite}">${icon(track.favorite ? "heart-filled" : "heart", 18)}</button>`;
}

function editButton(track: Track): string {
  return `<button type="button" class="icon-btn" data-action="edit-track" data-id="${esc(track.id)}" title="Edit metadata" aria-label="Edit metadata">${icon("pencil", 17)}</button>`;
}

function addToPlaylistButton(track: Track): string {
  return `<button type="button" class="icon-btn opt-wide" data-action="add-to-playlist" data-id="${esc(track.id)}" title="Add to playlist" aria-label="Add to playlist">${icon("folder-plus", 17)}</button>`;
}

function deleteButton(track: Track): string {
  return `<button type="button" class="icon-btn danger" data-action="delete-track" data-id="${esc(track.id)}" title="Delete from library" aria-label="Delete from library">${icon("trash", 17)}</button>`;
}

interface RowOptions {
  index?: number;
  showIndex?: boolean;
  badges?: string;
  actions: string;
  subtitle?: string;
  ariaLabel?: string;
}

/** Current playback pointer, mirrored here so row markup can be rendered synchronously. */
let rowPlaybackState: { currentTrackId: string | null; playing: boolean } = { currentTrackId: null, playing: false };

function renderTrackRow(track: Track, opts: RowOptions): string {
  const current = rowPlaybackState.currentTrackId === track.id;
  const playing = current && rowPlaybackState.playing;
  const subtitle = opts.subtitle ?? `${esc(track.artist)}${track.album ? ` · ${esc(track.album)}` : ""}`;
  return `<div class="track-row ${current ? "current" : ""} ${playing ? "is-playing" : ""}" data-action="play-row" data-id="${esc(track.id)}" role="button" tabindex="0" aria-label="${esc(opts.ariaLabel ?? `Play ${track.title} by ${track.artist}`)}">
    <div class="row-lead">
      ${opts.showIndex && opts.index !== undefined ? `<span class="row-num">${opts.index + 1}</span>` : ""}
      ${coverHtml(track, "cover-row")}
      <span class="eq" aria-hidden="true"><i></i><i></i><i></i></span>
    </div>
    <div class="row-main">
      <div class="row-title" title="${esc(track.title)}">${esc(track.title)}</div>
      <div class="row-sub" title="${esc(track.artist)}${track.album ? ` · ${esc(track.album)}` : ""}">${subtitle}</div>
    </div>
    <div class="row-meta">
      ${opts.badges ?? ""}
      ${langBadge(track)}
      <span class="row-duration" title="Duration">${track.isLive ? "Live" : formatTime(track.durationSeconds)}</span>
    </div>
    <div class="row-actions">${opts.actions}</div>
  </div>`;
}

function emptyState(iconName: IconName, title: string, text: string, actionsHtml = ""): string {
  return `<div class="empty-state">
    <div class="empty-icon">${icon(iconName, 30)}</div>
    <h3>${esc(title)}</h3>
    <p>${esc(text)}</p>
    ${actionsHtml ? `<div class="empty-actions">${actionsHtml}</div>` : ""}
  </div>`;
}

function switchHtml(attrs: string, checked: boolean, label: string): string {
  return `<label class="switch" title="${esc(label)}">
    <input type="checkbox" ${attrs} ${checked ? "checked" : ""} aria-label="${esc(label)}">
    <span class="slider" aria-hidden="true"></span>
  </label>`;
}

function listTotalDuration(tracks: Track[]): string {
  let total = 0;
  let unknown = 0;
  for (const t of tracks) {
    const d = usableDuration(t);
    if (d !== null) total += d;
    else unknown++;
  }
  if (total <= 0) return "";
  const base = formatDurationLong(total);
  return unknown > 0 ? `${base} +` : base;
}

// ---------------------------------------------------------------------------
// App bootstrap
// ---------------------------------------------------------------------------

export function startApp(store: AppStore, player: PlayerEngine): void {
  const view = byId("view");
  const mediaEl = byId<HTMLVideoElement>("media");
  const mediaHolder = byId("media-holder");
  const npRoot = byId("now-playing");
  const playerBar = byId("player-bar");
  const navDesktop = byId("nav-desktop");
  const navMobile = byId("nav-mobile");
  const sidebarFoot = byId("sidebar-foot");
  const fileInput = byId<HTMLInputElement>("file-input");

  let route: Route = parseRoute(location.hash);
  let searchQuery = "";
  let nowPlayingOpen = false;
  let lastSnapshot: PlayerSnapshot = player.getSnapshot();
  let lastRenderedTrackId: string | null = null;
  let currentListQueue: string[] = [];
  let storageText = "";
  let seeking = false;
  let pendingConfirm: (() => void | Promise<void>) | null = null;

  // ----- Static skeletons ---------------------------------------------------

  playerBar.innerHTML = `
    <div class="pb-progress" aria-hidden="true"><div class="pb-progress-fill" id="pb-progress-fill"></div></div>
    <div class="pb-inner">
      <button type="button" class="pb-track" data-action="open-now-playing" title="Open now playing" aria-label="Open now playing">
        <span class="pb-cover" id="pb-cover"></span>
        <span class="pb-meta">
          <span class="pb-title" id="pb-title">Nothing playing</span>
          <span class="pb-artist" id="pb-artist">Add media to get started</span>
        </span>
      </button>
      <div class="pb-controls">
        <button type="button" class="icon-btn toggle-btn" data-action="toggle-shuffle" title="Shuffle (S)" aria-label="Shuffle" aria-pressed="false">${icon("shuffle", 19)}</button>
        <button type="button" class="icon-btn" data-action="prev" title="Previous (←)" aria-label="Previous">${icon("skip-back", 20)}</button>
        <button type="button" class="play-btn pb-play" data-action="toggle-play" title="Play / Pause (Space)" aria-label="Play or pause" id="pb-play">${icon("play", 20)}</button>
        <button type="button" class="icon-btn" data-action="next" title="Next (→)" aria-label="Next" id="pb-next">${icon("skip-forward", 20)}</button>
        <button type="button" class="icon-btn toggle-btn" data-action="cycle-repeat" title="Repeat (R)" aria-label="Repeat mode" aria-pressed="false" id="pb-repeat">${icon("repeat", 19)}</button>
      </div>
      <div class="pb-right">
        <span class="pb-time" id="pb-time">0:00 / 0:00</span>
        <button type="button" class="icon-btn fav" data-action="toggle-fav-current" id="pb-fav" title="Favorite current track (F)" aria-label="Favorite current track">${icon("heart", 19)}</button>
        <div class="volume-wrap">
          <button type="button" class="icon-btn" data-action="toggle-mute" title="Mute (M)" aria-label="Mute" id="pb-mute">${icon("volume", 19)}</button>
          <input type="range" id="pb-volume" class="range volume-range" min="0" max="1" step="0.01" value="0.8" aria-label="Volume">
        </div>
        <button type="button" class="icon-btn pb-expand" data-action="open-now-playing" title="Open now playing" aria-label="Open now playing">${icon("chevron-down", 22)}</button>
      </div>
    </div>`;

  npRoot.innerHTML = `
    <div class="np-shell">
      <header class="np-head">
        <button type="button" class="icon-btn" data-action="close-now-playing" title="Collapse player (Esc)" aria-label="Collapse player">${icon("chevron-down", 24)}</button>
        <div class="np-head-title">Now Playing</div>
        <button type="button" class="icon-btn fav" data-action="toggle-fav-current" id="np-fav" title="Favorite current track (F)" aria-label="Favorite current track">${icon("heart", 20)}</button>
      </header>
      <div class="np-body">
        <div class="np-art" id="np-art">
          <div class="np-stage" id="np-stage" hidden></div>
          <div class="np-artwork" id="np-artwork"></div>
          <button type="button" class="icon-btn np-fullscreen" data-action="toggle-fullscreen" id="np-fullscreen" title="Fullscreen" aria-label="Toggle fullscreen">${icon("maximize", 20)}</button>
        </div>
        <div class="np-info">
          <div class="np-titles">
            <h2 id="np-title">Nothing playing</h2>
            <p id="np-subtitle">Choose something from your library</p>
          </div>
          <div class="np-badges" id="np-badges"></div>
          <div class="np-seek">
            <input type="range" id="np-seek" class="range seek-range" min="0" max="1000" step="1" value="0" aria-label="Seek">
            <div class="np-times"><span id="np-current">0:00</span><span id="np-duration">0:00</span></div>
          </div>
          <div class="np-controls">
            <button type="button" class="icon-btn toggle-btn" data-action="toggle-shuffle" title="Shuffle (S)" aria-label="Shuffle" aria-pressed="false">${icon("shuffle", 22)}</button>
            <button type="button" class="icon-btn np-skip" data-action="prev" title="Previous" aria-label="Previous" id="np-prev">${icon("skip-back", 28, "fill-icon")}</button>
            <button type="button" class="play-btn np-play" data-action="toggle-play" title="Play / Pause (Space)" aria-label="Play or pause" id="np-play">${icon("play", 28)}</button>
            <button type="button" class="icon-btn np-skip" data-action="next" title="Next" aria-label="Next" id="np-next">${icon("skip-forward", 28)}</button>
            <button type="button" class="icon-btn toggle-btn" data-action="cycle-repeat" title="Repeat (R)" aria-label="Repeat mode" aria-pressed="false" id="np-repeat">${icon("repeat", 22)}</button>
          </div>
          <div class="np-secondary">
            <div class="np-volume">
              <button type="button" class="icon-btn" data-action="toggle-mute" title="Mute (M)" aria-label="Mute" id="np-mute">${icon("volume", 20)}</button>
              <input type="range" id="np-volume" class="range volume-range" min="0" max="1" step="0.01" value="0.8" aria-label="Volume">
            </div>
            <div class="np-queue-info" id="np-queue-info"></div>
          </div>
          <div class="np-error" id="np-error" role="alert" hidden></div>
          <div class="np-hint">${icon("info", 14)} Audio keeps playing when you collapse this view, switch tabs, or lock your screen.</div>
        </div>
      </div>
    </div>`;

  // ----- Render: chrome -----------------------------------------------------

  const NAV_ITEMS: Array<{ name: Route["name"]; label: string; hash: string; icon: IconName }> = [
    { name: "library", label: "Library", hash: "#/library", icon: "library" },
    { name: "playlists", label: "Playlists", hash: "#/playlists", icon: "list-music" },
    { name: "favorites", label: "Favorites", hash: "#/favorites", icon: "heart" },
    { name: "history", label: "History", hash: "#/history", icon: "history" },
    { name: "rules", label: "Auto Rules", hash: "#/rules", icon: "sliders" },
  ];

  function renderChrome(): void {
    const state = store.getState();
    const activeName: Route["name"] = route.name === "playlist" ? "playlists" : route.name;
    const navHtml = NAV_ITEMS.map((item) => {
      const active = item.name === activeName;
      return `<a class="nav-item ${active ? "active" : ""}" href="${item.hash}" ${active ? 'aria-current="page"' : ""}>
        ${icon(item.icon, 20)}<span>${item.label}</span>
      </a>`;
    }).join("");
    navDesktop.innerHTML = navHtml;
    navMobile.innerHTML = NAV_ITEMS.map((item) => {
      const active = item.name === activeName;
      return `<a class="tab-item ${active ? "active" : ""}" href="${item.hash}" ${active ? 'aria-current="page"' : ""}>
        ${icon(item.icon, 21)}<span>${item.label}</span>
      </a>`;
    }).join("");

    const manualCount = state.playlists.length;
    const autoCount = state.rules.filter((r) => r.enabled).length;
    sidebarFoot.innerHTML = `
      <div class="foot-stats">
        <span><strong>${state.tracks.length}</strong> tracks</span>
        <span><strong>${manualCount}</strong> playlists</span>
        <span><strong>${autoCount}</strong> auto rules</span>
      </div>
      <p class="foot-note">${storageText ? esc(storageText) + " · " : ""}Stored locally in this browser</p>`;
  }

  // ----- Render: views ------------------------------------------------------

  function allTracksById(state: AppState): Map<string, Track> {
    return new Map(state.tracks.map((t) => [t.id, t]));
  }

  function tracksFromIds(ids: string[], byIdMap: Map<string, Track>): Track[] {
    const out: Track[] = [];
    for (const id of ids) {
      const t = byIdMap.get(id);
      if (t) out.push(t);
    }
    return out;
  }

  function warningBanner(state: AppState): string {
    if (state.warnings.length === 0) return "";
    return `<div class="banner banner-warn" role="status">${icon("info", 18)}<div>${state.warnings.map((w) => `<div>${esc(w)}</div>`).join("")}</div></div>`;
  }

  function filteredLibrary(state: AppState): Track[] {
    const q = searchQuery.trim().toLowerCase();
    if (!q) return state.tracks;
    return state.tracks.filter((t) => {
      const haystack = [t.title, t.artist, t.album, t.genre, t.language ?? "", languageLabel(t.language), t.mediaKind]
        .join(" ")
        .toLowerCase();
      return q.split(/\s+/).every((part) => haystack.includes(part));
    });
  }

  // --- Library ---

  function renderLibraryView(): string {
    const state = store.getState();
    const tracks = filteredLibrary(state);
    currentListQueue = tracks.map((t) => t.id);

    const allIds = state.tracks.map((t) => t.id);
    const header = `<div class="view-head">
        <div>
          <h1>Library</h1>
          <p class="view-sub">${state.tracks.length} track${state.tracks.length === 1 ? "" : "s"}${state.tracks.length > 0 ? ` · ${listTotalDuration(state.tracks)}` : ""}</p>
        </div>
        <div class="view-actions">
          <button type="button" class="btn btn-ghost" data-action="add-url">${icon("link", 17)}<span>Add URL</span></button>
          <button type="button" class="btn btn-primary" data-action="add-files">${icon("plus", 18)}<span>Add media</span></button>
        </div>
      </div>`;

    let importing = "";
    if (state.importing) {
      const { done, total, current } = state.importing;
      const pct = total > 0 ? Math.round((done / total) * 100) : 0;
      importing = `<div class="importing-card" role="status">
        <div class="spinner" aria-hidden="true"></div>
        <div class="importing-text">
          <strong>Importing ${done + 1} of ${total}</strong>
          <span>${esc(current)}</span>
        </div>
        <div class="importing-bar"><div style="width:${pct}%"></div></div>
      </div>`;
    }

    if (state.tracks.length === 0) {
      return `${header}${importing}
        ${emptyState(
          "music",
          "Your library is empty",
          "Add audio or video files from this device, or paste a direct media URL. Files stay on this device — nothing is uploaded.",
          `<button type="button" class="btn btn-primary" data-action="add-files">${icon("plus", 18)}<span>Add media files</span></button>
           <button type="button" class="btn btn-ghost" data-action="add-url">${icon("link", 17)}<span>Add from URL</span></button>`,
        )}
        <div class="tip-grid">
          <div class="tip-card">${icon("upload", 20)}<h4>MP3, AAC, FLAC, MP4, WebM…</h4><p>Tags, cover art, duration and language are read automatically when available.</p></div>
          <div class="tip-card">${icon("sparkles", 20)}<h4>Auto playlists</h4><p>Tracks are sorted into duration and language playlists by rules — no manual filing needed.</p></div>
          <div class="tip-card">${icon("heart", 20)}<h4>Playlists, favorites, history</h4><p>Everything is saved locally so it is still here after you close the tab.</p></div>
        </div>`;
    }

    const toolbar = `<div class="toolbar">
        <div class="search-box">
          ${icon("search", 18)}
          <input type="search" id="library-search" placeholder="Search title, artist, album, language…" value="${esc(searchQuery)}" autocomplete="off" aria-label="Search library">
        </div>
        <div class="toolbar-actions">
          <button type="button" class="btn btn-soft" data-action="play-all-library" ${tracks.length === 0 ? "disabled" : ""}>${icon("play", 16)}<span>Play</span></button>
          <button type="button" class="btn btn-soft" data-action="shuffle-library" ${tracks.length === 0 ? "disabled" : ""}>${icon("shuffle", 16)}<span>Shuffle</span></button>
        </div>
      </div>
      ${searchQuery.trim() ? `<div class="result-count">${tracks.length} result${tracks.length === 1 ? "" : "s"} for “${esc(searchQuery.trim())}”</div>` : ""}`;

    let list: string;
    if (tracks.length === 0) {
      list = emptyState("search", "No tracks match your search", "Try a different title, artist, or language — or clear the search box.");
    } else {
      list = `<div class="track-list card">${tracks
        .map((t) =>
          renderTrackRow(t, {
            badges: "",
            actions: `${favButton(t)}${addToPlaylistButton(t)}${editButton(t)}${deleteButton(t)}`,
          }),
        )
        .join("")}</div>`;
    }

    return `${header}${importing}${warningBanner(state)}${toolbar}${list}`;
  }

  // --- Playlists index ---

  function playlistDuration(pl: ManualPlaylist, byIdMap: Map<string, Track>): string {
    return listTotalDuration(tracksFromIds(pl.trackIds, byIdMap));
  }

  function renderPlaylistsView(): string {
    const state = store.getState();
    const byIdMap = allTracksById(state);

    const manualRows = state.playlists
      .map((pl) => {
        const validIds = pl.trackIds.filter((id) => byIdMap.has(id));
        const duration = playlistDuration(pl, byIdMap);
        return `<div class="pl-row card">
          <a class="pl-link" href="${playlistHash(pl.id)}">
            <span class="pl-icon">${icon("list-music", 20)}</span>
            <span class="pl-text">
              <span class="pl-name">${esc(pl.name)}</span>
              <span class="pl-meta">${validIds.length} track${validIds.length === 1 ? "" : "s"}${duration ? ` · ${duration}` : ""}</span>
            </span>
          </a>
          <div class="pl-actions">
            <button type="button" class="icon-btn" data-action="rename-playlist" data-id="${esc(pl.id)}" title="Rename playlist" aria-label="Rename playlist">${icon("pencil", 17)}</button>
            <button type="button" class="icon-btn danger" data-action="delete-playlist" data-id="${esc(pl.id)}" title="Delete playlist" aria-label="Delete playlist">${icon("trash", 17)}</button>
          </div>
        </div>`;
      })
      .join("");

    const autoRules = state.rules.filter((r) => r.enabled);
    const autoRows = autoRules
      .map((rule) => {
        const m = state.memberships[rule.id];
        const count = m ? m.trackIds.length : 0;
        return { rule, count };
      })
      .filter((x) => x.count > 0)
      .map(({ rule, count }) => {
        const pinned = state.overrides.filter((o) => o.playlistId === rule.id).length;
        return `<div class="pl-row card">
          <a class="pl-link" href="${playlistHash(rule.id)}">
            <span class="pl-icon pl-icon-auto">${icon(DIMENSION_ICON[rule.dimension], 20)}</span>
            <span class="pl-text">
              <span class="pl-name">${esc(rule.name)} <span class="badge badge-auto">${icon("sparkles", 11)} Auto</span></span>
              <span class="pl-meta">${count} track${count === 1 ? "" : "s"}${pinned > 0 ? ` · ${pinned} pinned` : ""} · ${esc(describeCondition(rule.condition))}</span>
            </span>
          </a>
          <div class="pl-actions">
            <a class="btn btn-ghost btn-sm" href="${playlistHash(rule.id)}">Open</a>
          </div>
        </div>`;
      })
      .join("");

    const manualSection = `<section class="section">
        <div class="section-head"><h2>Your playlists</h2><span class="section-count">${state.playlists.length}</span></div>
        ${state.playlists.length > 0 ? `<div class="pl-list">${manualRows}</div>` : `<div class="card pad muted">No manual playlists yet. Create one and add tracks in any order you like.</div>`}
      </section>`;

    const autoSection = `<section class="section">
        <div class="section-head">
          <h2>Auto playlists</h2>
          <span class="section-count">${autoRules.filter((r) => (state.memberships[r.id]?.trackIds.length ?? 0) > 0).length}</span>
          <a class="section-link" href="#/rules">Manage rules ${icon("chevron-right", 14)}</a>
        </div>
        ${autoRows.length > 0 ? `<div class="pl-list">${autoRows}</div>` : `<div class="card pad muted">Auto playlists appear here as soon as your library has tracks that match a rule. Open <a href="#/rules">Auto Rules</a> to see all rules and turn them on or off.</div>`}
      </section>`;

    return `<div class="view-head">
        <div>
          <h1>Playlists</h1>
          <p class="view-sub">Manual playlists you curate, plus auto playlists generated from rules</p>
        </div>
        <div class="view-actions">
          <button type="button" class="btn btn-primary" data-action="new-playlist">${icon("plus", 18)}<span>New playlist</span></button>
        </div>
      </div>
      ${warningBanner(state)}${manualSection}${autoSection}`;
  }

  // --- Playlist detail ---

  function renderPlaylistDetail(id: string): string {
    const state = store.getState();
    const byIdMap = allTracksById(state);
    const manual = state.playlists.find((p) => p.id === id);
    if (manual) return renderManualPlaylistDetail(manual, state, byIdMap);
    const rule = state.rules.find((r) => r.id === id);
    if (rule) return renderAutoPlaylistDetail(rule, state, byIdMap);
    return `<div class="crumb"><a href="#/playlists">${icon("chevron-left", 16)} Playlists</a></div>
      ${emptyState("list-music", "Playlist not found", "It may have been deleted. Head back to your playlists to pick another one.", `<a class="btn btn-primary" href="#/playlists">Back to playlists</a>`)}`;
  }

  function renderManualPlaylistDetail(pl: ManualPlaylist, state: AppState, byIdMap: Map<string, Track>): string {
    const tracks = tracksFromIds(pl.trackIds, byIdMap);
    currentListQueue = tracks.map((t) => t.id);
    const duration = listTotalDuration(tracks);
    const count = tracks.length;

    const header = `<div class="crumb"><a href="#/playlists">${icon("chevron-left", 16)} Playlists</a></div>
      <div class="detail-head">
        <div class="detail-cover">${icon("list-music", 34)}</div>
        <div class="detail-info">
          <span class="eyebrow">Manual playlist</span>
          <h1>${esc(pl.name)}</h1>
          <p class="view-sub">${count} track${count === 1 ? "" : "s"}${duration ? ` · ${duration}` : ""}</p>
          <div class="detail-actions">
            <button type="button" class="btn btn-primary" data-action="play-manual" data-id="${esc(pl.id)}" ${count === 0 ? "disabled" : ""}>${icon("play", 16)}<span>Play</span></button>
            <button type="button" class="btn btn-soft" data-action="shuffle-manual" data-id="${esc(pl.id)}" ${count === 0 ? "disabled" : ""}>${icon("shuffle", 16)}<span>Shuffle</span></button>
            <button type="button" class="btn btn-soft" data-action="manual-add-tracks" data-id="${esc(pl.id)}">${icon("plus", 16)}<span>Add tracks</span></button>
            <button type="button" class="icon-btn" data-action="rename-playlist" data-id="${esc(pl.id)}" title="Rename playlist" aria-label="Rename playlist">${icon("pencil", 18)}</button>
            <button type="button" class="icon-btn danger" data-action="delete-playlist" data-id="${esc(pl.id)}" title="Delete playlist" aria-label="Delete playlist">${icon("trash", 18)}</button>
          </div>
        </div>
      </div>`;

    if (tracks.length === 0) {
      return `${header}${emptyState(
        "list-music",
        "This playlist is empty",
        "Add some tracks from your library to start building this playlist.",
        `<button type="button" class="btn btn-primary" data-action="manual-add-tracks" data-id="${esc(pl.id)}">${icon("plus", 18)}<span>Add tracks</span></button>`,
      )}`;
    }

    const rows = tracks
      .map((t, index) =>
        renderTrackRow(t, {
          showIndex: true,
          index,
          actions: `<button type="button" class="icon-btn" data-action="move-up" data-id="${esc(t.id)}" data-playlist="${esc(pl.id)}" title="Move up" aria-label="Move up" ${index === 0 ? "disabled" : ""}>${icon("arrow-up", 17)}</button>
            <button type="button" class="icon-btn" data-action="move-down" data-id="${esc(t.id)}" data-playlist="${esc(pl.id)}" title="Move down" aria-label="Move down" ${index === tracks.length - 1 ? "disabled" : ""}>${icon("arrow-down", 17)}</button>
            ${favButton(t)}
            <button type="button" class="icon-btn danger" data-action="remove-from-playlist" data-id="${esc(t.id)}" data-playlist="${esc(pl.id)}" title="Remove from playlist" aria-label="Remove from playlist">${icon("x", 18)}</button>`,
        }),
      )
      .join("");

    return `${header}
      <p class="hint-line">${icon("info", 15)} Use the arrows to reorder tracks. Changes are saved automatically.</p>
      <div class="track-list card">${rows}</div>`;
  }

  function renderAutoPlaylistDetail(rule: AutoPlaylistRule, state: AppState, byIdMap: Map<string, Track>): string {
    const membership: Membership | undefined = state.memberships[rule.id];
    const memberIds = membership?.trackIds ?? [];
    const tracks = tracksFromIds(memberIds, byIdMap);
    currentListQueue = tracks.map((t) => t.id);
    const overrides = state.overrides.filter((o) => o.playlistId === rule.id);
    const overrideByTrack = new Map(overrides.map((o) => [o.trackId, o.mode]));
    const count = tracks.length;

    const header = `<div class="crumb"><a href="#/playlists">${icon("chevron-left", 16)} Playlists</a></div>
      <div class="detail-head">
        <div class="detail-cover detail-cover-auto">${icon(DIMENSION_ICON[rule.dimension], 34)}</div>
        <div class="detail-info">
          <span class="eyebrow">${icon("sparkles", 13)} Auto playlist · ${esc(rule.dimension)}</span>
          <h1>${esc(rule.name)}</h1>
          <p class="view-sub">${count} track${count === 1 ? "" : "s"} · Rule: ${esc(describeCondition(rule.condition))}</p>
          <div class="detail-actions">
            <button type="button" class="btn btn-primary" data-action="play-auto" data-id="${esc(rule.id)}" ${count === 0 || !rule.enabled ? "disabled" : ""}>${icon("play", 16)}<span>Play</span></button>
            <button type="button" class="btn btn-soft" data-action="shuffle-auto" data-id="${esc(rule.id)}" ${count === 0 || !rule.enabled ? "disabled" : ""}>${icon("shuffle", 16)}<span>Shuffle</span></button>
            <button type="button" class="btn btn-soft" data-action="auto-pin-tracks" data-id="${esc(rule.id)}" ${!rule.enabled ? "disabled" : ""}>${icon("pin", 16)}<span>Pin tracks</span></button>
            <a class="btn btn-ghost" href="#/rules">${icon("sliders", 16)}<span>Rules</span></a>
          </div>
        </div>
      </div>`;

    const notice = rule.enabled
      ? `<p class="hint-line">${icon("info", 15)} Auto-generated playlist — membership follows the rule. Pin tracks in or out to override it.</p>`
      : `<div class="banner banner-warn" role="status">${icon("info", 18)}<div>This auto playlist is turned off in <a href="#/rules">Auto Rules</a>. No tracks are shown for disabled rules.</div></div>`;

    if (!rule.enabled) return `${header}${notice}`;

    if (tracks.length === 0) {
      return `${header}${notice}${emptyState(
        "sparkles",
        "No tracks match this rule yet",
        "Add tracks to your library, or pin a track into this playlist to override the rule.",
        `<button type="button" class="btn btn-primary" data-action="auto-pin-tracks" data-id="${esc(rule.id)}">${icon("pin", 18)}<span>Pin tracks</span></button>`,
      )}`;
    }

    const rows = tracks
      .map((t) => {
        const mode = overrideByTrack.get(t.id);
        const pinnedBadge = mode === "include" ? `<span class="badge badge-pin" title="Pinned into this playlist">${icon("pin", 11)} Pinned in</span>` : "";
        const actions = `${
          mode === "include"
            ? `<button type="button" class="icon-btn active" data-action="remove-override" data-id="${esc(t.id)}" data-playlist="${esc(rule.id)}" title="Remove pin (back to rule)" aria-label="Remove pin">${icon("pin", 17)}</button>`
            : ""
        }<button type="button" class="icon-btn" data-action="pin-out" data-id="${esc(t.id)}" data-playlist="${esc(rule.id)}" title="Pin out of this playlist" aria-label="Pin out of this playlist">${icon("pin-off", 17)}</button>
         ${favButton(t)}${editButton(t)}`;
        return renderTrackRow(t, { badges: pinnedBadge, actions });
      })
      .join("");

    return `${header}${notice}<div class="track-list card">${rows}</div>`;
  }

  // --- Favorites ---

  function renderFavoritesView(): string {
    const state = store.getState();
    const favorites = state.tracks.filter((t) => t.favorite);
    currentListQueue = favorites.map((t) => t.id);

    const header = `<div class="view-head">
        <div>
          <h1>Favorites</h1>
          <p class="view-sub">${favorites.length} track${favorites.length === 1 ? "" : "s"}${favorites.length > 0 ? ` · ${listTotalDuration(favorites)}` : ""}</p>
        </div>
        <div class="view-actions">
          <button type="button" class="btn btn-soft" data-action="play-favorites" ${favorites.length === 0 ? "disabled" : ""}>${icon("play", 16)}<span>Play</span></button>
          <button type="button" class="btn btn-soft" data-action="shuffle-favorites" ${favorites.length === 0 ? "disabled" : ""}>${icon("shuffle", 16)}<span>Shuffle</span></button>
        </div>
      </div>`;

    if (favorites.length === 0) {
      return `${header}${emptyState(
        "heart",
        "No favorites yet",
        "Tap the heart on any track to keep it here for quick access.",
        `<a class="btn btn-primary" href="#/library">${icon("library", 17)}<span>Browse library</span></a>`,
      )}`;
    }

    const rows = favorites
      .map((t) =>
        renderTrackRow(t, {
          badges: "",
          actions: `${favButton(t)}${addToPlaylistButton(t)}${editButton(t)}`,
        }),
      )
      .join("");
    return `${header}<div class="track-list card">${rows}</div>`;
  }

  // --- History ---

  function renderHistoryView(): string {
    const state = store.getState();
    const byIdMap = allTracksById(state);
    const entries = state.history.filter((h) => byIdMap.has(h.trackId));
    currentListQueue = entries.map((h) => h.trackId);
    const now = Date.now();

    const header = `<div class="view-head">
        <div>
          <h1>History</h1>
          <p class="view-sub">${entries.length} recently played track${entries.length === 1 ? "" : "s"}</p>
        </div>
        <div class="view-actions">
          <button type="button" class="btn btn-ghost danger-text" data-action="clear-history" ${entries.length === 0 ? "disabled" : ""}>${icon("trash", 16)}<span>Clear history</span></button>
        </div>
      </div>`;

    if (entries.length === 0) {
      return `${header}${emptyState("history", "Nothing played yet", "Tracks you play will show up here so you can jump back in.", `<a class="btn btn-primary" href="#/library">${icon("library", 17)}<span>Browse library</span></a>`)}`;
    }

    const rows = entries
      .map((entry) => {
        const t = byIdMap.get(entry.trackId);
        if (!t) return "";
        return renderTrackRow(t, {
          subtitle: `${icon("history", 12)} Played ${esc(formatRelativeTime(entry.playedAt, now))} · ${esc(t.artist)}`,
          actions: `${favButton(t)}${addToPlaylistButton(t)}`,
        });
      })
      .join("");

    return `${header}<div class="track-list card">${rows}</div>`;
  }

  // --- Rules ---

  function renderRuleRow(rule: AutoPlaylistRule, state: AppState, byIdMap: Map<string, Track>): string {
    const m = state.memberships[rule.id];
    const count = m ? m.trackIds.filter((id) => byIdMap.has(id)).length : 0;
    const pins = state.overrides.filter((o) => o.playlistId === rule.id).length;
    const origin = rule.builtin ? `<span class="badge badge-muted">Built-in</span>` : rule.autoGenerated ? `<span class="badge badge-auto">Auto</span>` : `<span class="badge badge-muted">Custom</span>`;
    return `<div class="rule-row ${rule.enabled ? "" : "disabled"}">
      <span class="rule-icon ${rule.enabled ? "" : "off"}">${icon(DIMENSION_ICON[rule.dimension], 19)}</span>
      <div class="rule-main">
        <div class="rule-name">${esc(rule.name)} ${origin}</div>
        <div class="rule-desc">${esc(describeCondition(rule.condition))}</div>
      </div>
      <div class="rule-count" title="${rule.enabled ? `${count} track(s) in this auto playlist` : "Rule disabled"}">${rule.enabled ? `<strong>${count}</strong> track${count === 1 ? "" : "s"}${pins > 0 ? ` · ${pins} pinned` : ""}` : "Turned off"}</div>
      ${rule.enabled ? `<a class="btn btn-ghost btn-sm rule-open" href="${playlistHash(rule.id)}">Open</a>` : `<span class="rule-open"></span>`}
      ${switchHtml(`data-change="toggle-rule" data-id="${esc(rule.id)}"`, rule.enabled, `${rule.enabled ? "Disable" : "Enable"} rule ${rule.name}`)}
    </div>`;
  }

  function renderRulesView(): string {
    const state = store.getState();
    const byIdMap = allTracksById(state);
    const durationRules = state.rules.filter((r) => r.dimension === "duration");
    const languageRules = state.rules.filter((r) => r.dimension === "language");
    const combinedRules = state.rules.filter((r) => r.dimension === "combined");
    const enabledAutoCount = state.rules.filter((r) => r.enabled).length;

    const overrideRows = state.overrides
      .map((o) => {
        const rule = state.rules.find((r) => r.id === o.playlistId);
        const track = byIdMap.get(o.trackId);
        if (!rule || !track) return "";
        return `<div class="override-row">
          <span class="override-icon mode-${o.mode}">${icon(o.mode === "include" ? "pin" : "pin-off", 17)}</span>
          <div class="override-main">
            <div class="override-title">${esc(track.title)}</div>
            <div class="override-sub">${esc(track.artist)} · ${o.mode === "include" ? "Pinned into" : "Pinned out of"} “${esc(rule.name)}”</div>
          </div>
          <button type="button" class="icon-btn danger" data-action="remove-override" data-id="${esc(o.trackId)}" data-playlist="${esc(o.playlistId)}" title="Remove pin" aria-label="Remove pin">${icon("x", 18)}</button>
        </div>`;
      })
      .join("");

    const combinedInfo = state.settings.combinedPlaylistsEnabled
      ? `<p class="hint-line">${icon("info", 15)} Combined playlists are on: each language gets “Short”, “Medium”, “Long”, “Extended” and “Marathon” playlists. Currently ${enabledAutoCount} of ${state.rules.length} auto playlists are enabled.</p>`
      : `<p class="hint-line">${icon("info", 15)} Combined playlists are off. Duration and language playlists are still generated separately.</p>`;

    return `<div class="view-head">
        <div>
          <h1>Auto Rules</h1>
          <p class="view-sub">Auto playlists are generated from these rules and refreshed whenever tracks or rules change.</p>
        </div>
      </div>
      ${warningBanner(state)}
      <div class="card settings-card">
        <div class="setting-row">
          <span class="rule-icon">${icon("sparkles", 19)}</span>
          <div class="setting-main">
            <div class="rule-name">Combined playlists <span class="badge badge-muted">duration × language</span></div>
            <div class="rule-desc">Also create playlists like “Medium Japanese” for each language in your library. Up to 50 auto playlists in total — extra rules are skipped and reported here.</div>
          </div>
          ${switchHtml('data-change="toggle-combined"', state.settings.combinedPlaylistsEnabled, "Toggle combined playlists")}
        </div>
        ${combinedInfo}
      </div>

      <section class="section">
        <div class="section-head"><h2>Duration buckets</h2><span class="section-count">${durationRules.length}</span></div>
        <p class="hint-line">${icon("info", 15)} Half-open ranges [min, max): a track of exactly 30:00 belongs to Long. Live streams and tracks without a valid duration are excluded from duration playlists.</p>
        <div class="card rule-list">${durationRules.map((r) => renderRuleRow(r, state, byIdMap)).join("")}</div>
      </section>

      <section class="section">
        <div class="section-head"><h2>Language playlists</h2><span class="section-count">${languageRules.length}</span></div>
        <p class="hint-line">${icon("info", 15)} One rule is generated per language found in your library (from file tags or manual edits). Tracks without a language go to Unknown Language. Language auto-detection from audio is a v2 feature — edit a track to set its language manually.</p>
        <div class="card rule-list">${languageRules.map((r) => renderRuleRow(r, state, byIdMap)).join("")}</div>
      </section>

      <section class="section">
        <div class="section-head"><h2>Combined playlists</h2><span class="section-count">${combinedRules.length}</span></div>
        ${
          combinedRules.length > 0
            ? `<div class="card rule-list">${combinedRules.map((r) => renderRuleRow(r, state, byIdMap)).join("")}</div>`
            : `<div class="card pad muted">${
                state.settings.combinedPlaylistsEnabled
                  ? "No combined playlists yet — add tracks with a known language to generate them."
                  : "Combined playlists are turned off. Enable the switch above to generate playlists such as “Medium Japanese”."
              }</div>`
        }
      </section>

      <section class="section">
        <div class="section-head"><h2>Pinned overrides</h2><span class="section-count">${state.overrides.length}</span></div>
        <p class="hint-line">${icon("info", 15)} Pins force a track into (pinned in) or out of (pinned out) an auto playlist. Remove a pin to return the track to rule-based membership.</p>
        <div class="card">${overrideRows || `<div class="pad muted">No pinned tracks yet. Open an auto playlist and use “Pin tracks” or the pin-out button on a row.</div>`}</div>
      </section>

      <section class="section">
        <div class="section-head"><h2>Default duration buckets</h2></div>
        <div class="card bucket-table">
          ${DURATION_BUCKETS.map(
            (b) => `<div class="bucket-row"><span class="bucket-name">${esc(b.name)}</span><span class="bucket-range">${
              b.maxSeconds === null ? `${formatTime(b.minSeconds)} and longer` : `${formatTime(b.minSeconds)} – ${formatTime(b.maxSeconds)}`
            }</span></div>`,
          ).join("")}
        </div>
      </section>`;
  }

  // ----- Render dispatch ----------------------------------------------------

  function currentViewHtml(): string {
    switch (route.name) {
      case "library":
        return renderLibraryView();
      case "playlists":
        currentListQueue = [];
        return renderPlaylistsView();
      case "playlist":
        return renderPlaylistDetail(route.id);
      case "favorites":
        return renderFavoritesView();
      case "history":
        return renderHistoryView();
      case "rules":
        currentListQueue = [];
        return renderRulesView();
    }
  }

  function renderView(): void {
    withFocusPreserved(view, () => {
      view.innerHTML = currentViewHtml();
    });
    syncRowStates(lastSnapshot);
  }

  function renderAll(): void {
    renderChrome();
    renderView();
    syncPlayerUI(player.getSnapshot());
  }

  // ----- Player UI sync -----------------------------------------------------

  function currentTrack(snapshot: PlayerSnapshot): Track | undefined {
    if (!snapshot.currentTrackId) return undefined;
    return store.getState().tracks.find((t) => t.id === snapshot.currentTrackId);
  }

  function syncRowStates(snapshot: PlayerSnapshot): void {
    rowPlaybackState = { currentTrackId: snapshot.currentTrackId, playing: snapshot.playing };
    const rows = view.querySelectorAll<HTMLElement>(".track-row[data-id]");
    rows.forEach((row) => {
      const isCurrent = row.dataset.id === snapshot.currentTrackId;
      row.classList.toggle("current", isCurrent);
      row.classList.toggle("is-playing", isCurrent && snapshot.playing);
      if (isCurrent) row.setAttribute("aria-current", "true");
      else row.removeAttribute("aria-current");
    });
  }

  function syncPlayerUI(snapshot: PlayerSnapshot): void {
    const track = currentTrack(snapshot);
    const isVideo = track?.mediaKind === "video";
    const duration = snapshot.duration;
    const pct = duration && duration > 0 ? Math.min(100, (snapshot.position / duration) * 100) : 0;

    // Track changed: open the full player automatically for video, close it when nothing is loaded.
    if (snapshot.currentTrackId !== lastRenderedTrackId) {
      lastRenderedTrackId = snapshot.currentTrackId;
      if (snapshot.currentTrackId === null) {
        if (nowPlayingOpen) closeNowPlaying();
      } else if (isVideo && !nowPlayingOpen) {
        openNowPlaying();
      }
    }

    // --- Mini player bar ---
    const pbCover = byId("pb-cover");
    pbCover.innerHTML = coverHtml(track, "cover-xs");
    byId("pb-title").textContent = track ? track.title : "Nothing playing";
    byId("pb-artist").textContent = track ? `${track.artist}${track.album ? ` · ${track.album}` : ""}` : "Add media to get started";
    byId("pb-play").innerHTML = icon(snapshot.playing ? "pause" : "play", 20);
    byId("pb-play").setAttribute("aria-label", snapshot.playing ? "Pause" : "Play");
    byId("pb-progress-fill").style.width = `${pct}%`;
    byId("pb-time").textContent = `${formatTime(snapshot.position)} / ${formatTime(duration)}`;
    const pbFav = byId("pb-fav");
    pbFav.innerHTML = icon(track?.favorite ? "heart-filled" : "heart", 19);
    pbFav.classList.toggle("active", track?.favorite === true);
    pbFav.toggleAttribute("disabled", !track);
    const pbMute = byId("pb-mute");
    pbMute.innerHTML = icon(snapshot.muted || snapshot.volume === 0 ? "volume-x" : "volume", 19);
    const pbVolume = byId<HTMLInputElement>("pb-volume");
    if (document.activeElement !== pbVolume) pbVolume.value = String(snapshot.muted ? 0 : snapshot.volume);
    byId<HTMLButtonElement>("pb-next").disabled = !snapshot.hasNext;

    // --- Now playing overlay ---
    const npTitle = byId("np-title");
    npTitle.textContent = track ? track.title : "Nothing playing";
    byId("np-subtitle").textContent = track
      ? `${track.artist}${track.album ? ` · ${track.album}` : ""}`
      : "Choose something from your library";
    byId("np-badges").innerHTML = track ? `${kindBadges(track)}<span class="badge badge-lang">${esc(languageLabel(track.language))}</span>` : "";
    byId("np-artwork").innerHTML = coverHtml(track, "cover-xl");
    const npFav = byId("np-fav");
    npFav.innerHTML = icon(track?.favorite ? "heart-filled" : "heart", 20);
    npFav.classList.toggle("active", track?.favorite === true);
    npFav.toggleAttribute("disabled", !track);
    byId("np-play").innerHTML = icon(snapshot.playing ? "pause" : "play", 28);
    byId("np-play").setAttribute("aria-label", snapshot.playing ? "Pause" : "Play");
    byId("np-current").textContent = formatTime(snapshot.position);
    byId("np-duration").textContent = snapshot.duration !== null ? formatTime(duration) : track?.isLive ? "Live" : "--:--";

    const npSeek = byId<HTMLInputElement>("np-seek");
    npSeek.disabled = duration === null || duration <= 0 || !track;
    if (!seeking) npSeek.value = duration && duration > 0 ? String(Math.round((snapshot.position / duration) * 1000)) : "0";

    const npMute = byId("np-mute");
    npMute.innerHTML = icon(snapshot.muted || snapshot.volume === 0 ? "volume-x" : "volume", 20);
    const npVolume = byId<HTMLInputElement>("np-volume");
    if (document.activeElement !== npVolume) npVolume.value = String(snapshot.muted ? 0 : snapshot.volume);

    const queueIndex = snapshot.currentTrackId ? snapshot.queueIds.indexOf(snapshot.currentTrackId) : -1;
    byId("np-queue-info").textContent =
      queueIndex >= 0 ? `Track ${queueIndex + 1} of ${snapshot.queueIds.length} in queue` : "";
    byId<HTMLButtonElement>("np-next").disabled = !snapshot.hasNext;
    byId<HTMLButtonElement>("np-prev").disabled = !snapshot.hasPrevious;

    const errorEl = byId("np-error");
    errorEl.hidden = !snapshot.error;
    errorEl.textContent = snapshot.error ?? "";

    // All shuffle / repeat controls (mini bar + overlay)
    document.querySelectorAll<HTMLButtonElement>('[data-action="toggle-shuffle"]').forEach((btn) => {
      btn.classList.toggle("active", snapshot.shuffle);
      btn.setAttribute("aria-pressed", String(snapshot.shuffle));
    });
    document.querySelectorAll<HTMLButtonElement>('[data-action="cycle-repeat"]').forEach((btn) => {
      btn.classList.toggle("active", snapshot.repeat !== "off");
      btn.setAttribute("aria-pressed", String(snapshot.repeat !== "off"));
      btn.title = `${REPEAT_LABEL[snapshot.repeat]} — click to change (R)`;
      btn.setAttribute("aria-label", REPEAT_LABEL[snapshot.repeat]);
      btn.innerHTML = icon(snapshot.repeat === "one" ? "repeat-one" : "repeat", btn.closest(".np-controls") ? 22 : 19);
    });

    playerBar.classList.toggle("is-playing", snapshot.playing);
    playerBar.classList.toggle("has-track", Boolean(track));

    renderMediaPlacement(isVideo === true);

    const fullscreenBtn = byId("np-fullscreen");
    fullscreenBtn.hidden = !(isVideo && nowPlayingOpen);
    fullscreenBtn.innerHTML = icon(document.fullscreenElement ? "minimize" : "maximize", 20);

    document.title = track ? `${snapshot.playing ? "▶ " : ""}${track.title} — ${track.artist} · Player` : "Player";
  }

  function renderMediaPlacement(isVideo: boolean): void {
    const npStage = byId("np-stage");
    const npArt = byId("np-art");
    const npArtwork = byId("np-artwork");
    const showVideo = nowPlayingOpen && isVideo;
    npArt.classList.toggle("is-video", showVideo);
    npStage.hidden = !showVideo;
    npArtwork.hidden = showVideo;
    const target = showVideo ? npStage : mediaHolder;
    if (mediaEl.parentElement !== target) target.appendChild(mediaEl);
  }

  function openNowPlaying(): void {
    if (nowPlayingOpen) return;
    nowPlayingOpen = true;
    npRoot.classList.add("open");
    npRoot.removeAttribute("aria-hidden");
    document.body.classList.add("np-open");
    syncPlayerUI(player.getSnapshot());
    const closeBtn = npRoot.querySelector<HTMLElement>('[data-action="close-now-playing"]');
    closeBtn?.focus({ preventScroll: true });
  }

  function closeNowPlaying(): void {
    if (!nowPlayingOpen) return;
    if (document.fullscreenElement && npRoot.contains(document.fullscreenElement)) {
      void document.exitFullscreen().catch(() => undefined);
    }
    nowPlayingOpen = false;
    npRoot.classList.remove("open");
    npRoot.setAttribute("aria-hidden", "true");
    document.body.classList.remove("np-open");
    renderMediaPlacement(false);
  }

  // ----- Modals -------------------------------------------------------------

  function confirmDialog(title: string, message: string, confirmLabel: string, onConfirm: () => void | Promise<void>): void {
    pendingConfirm = onConfirm;
    openModal(`${modalHeader(title)}
      <div class="modal-body"><p class="modal-text">${esc(message)}</p></div>
      <div class="modal-foot">
        <button type="button" class="btn btn-ghost" data-action="close-modal">Cancel</button>
        <button type="button" class="btn btn-danger" data-action="confirm-yes">${esc(confirmLabel)}</button>
      </div>`);
  }

  function openPlaylistNameModal(existing?: ManualPlaylist): void {
    const modal = openModal(`${modalHeader(existing ? "Rename playlist" : "New playlist")}
      <form id="playlist-form">
        <div class="modal-body">
          <label class="field"><span>Name</span>
            <input type="text" id="playlist-name" name="name" maxlength="80" required placeholder="e.g. Road trip mix" value="${esc(existing?.name ?? "")}" autocomplete="off">
          </label>
        </div>
        <div class="modal-foot">
          <button type="button" class="btn btn-ghost" data-action="close-modal">Cancel</button>
          <button type="submit" class="btn btn-primary">${existing ? "Save" : "Create playlist"}</button>
        </div>
      </form>`);
    modal.querySelector<HTMLFormElement>("#playlist-form")?.addEventListener("submit", async (event) => {
      event.preventDefault();
      const input = modal.querySelector<HTMLInputElement>("#playlist-name");
      const name = input?.value.trim() ?? "";
      if (!name) return;
      if (existing) {
        await store.renamePlaylist(existing.id, name);
        toast("Playlist renamed", "success");
      } else {
        const created = await store.createPlaylist(name);
        if (created) toast(`Created “${created.name}”`, "success");
      }
      closeModal();
    });
  }

  function openAddUrlModal(): void {
    const modal = openModal(`${modalHeader("Add media from URL")}
      <form id="url-form">
        <div class="modal-body">
          <label class="field"><span>Direct media URL</span>
            <input type="url" id="url-input" name="url" required placeholder="https://example.com/audio.mp3" autocomplete="off" spellcheck="false">
            <small>Link directly to an audio or video file (MP3, FLAC, MP4, WebM…). The server must allow cross-origin playback.</small>
          </label>
          <div class="field-grid">
            <label class="field"><span>Title <em>(optional)</em></span>
              <input type="text" id="url-title" name="title" maxlength="160" placeholder="Defaults to the file name" autocomplete="off">
            </label>
            <label class="field"><span>Artist <em>(optional)</em></span>
              <input type="text" id="url-artist" name="artist" maxlength="160" placeholder="Unknown Artist" autocomplete="off">
            </label>
          </div>
          <fieldset class="field radio-field">
            <legend>Media type</legend>
            <label class="radio-option"><input type="radio" name="kind" value="audio" checked><span>${icon("music", 16)} Audio</span></label>
            <label class="radio-option"><input type="radio" name="kind" value="video"><span>${icon("video", 16)} Video</span></label>
          </fieldset>
        </div>
        <div class="modal-foot">
          <button type="button" class="btn btn-ghost" data-action="close-modal">Cancel</button>
          <button type="submit" class="btn btn-primary" id="url-submit">Add to library</button>
        </div>
      </form>`, { label: "Add media from URL" });

    modal.querySelector<HTMLFormElement>("#url-form")?.addEventListener("submit", async (event) => {
      event.preventDefault();
      const urlInput = modal.querySelector<HTMLInputElement>("#url-input");
      const url = urlInput?.value.trim() ?? "";
      if (!url) return;
      if (urlInput) urlInput.setCustomValidity("");
      const kind = (modal.querySelector<HTMLInputElement>('input[name="kind"]:checked')?.value ?? "audio") as MediaKind;
      const submit = modal.querySelector<HTMLButtonElement>("#url-submit");
      if (submit) {
        submit.disabled = true;
        submit.textContent = "Checking URL…";
      }
      try {
        const result = await store.addUrlTrack({
          url,
          title: modal.querySelector<HTMLInputElement>("#url-title")?.value ?? "",
          artist: modal.querySelector<HTMLInputElement>("#url-artist")?.value ?? "",
          mediaKind: kind,
        });
        if (result.ok) {
          closeModal();
          toast("Added to library", "success");
        } else if (result.reason === "duplicate") {
          closeModal();
          toast("That URL is already in your library", "info");
        } else {
          if (urlInput) {
            urlInput.setCustomValidity("Enter a valid http:// or https:// URL");
            urlInput.reportValidity();
          }
          if (submit) {
            submit.disabled = false;
            submit.textContent = "Add to library";
          }
        }
      } catch (error) {
        toast(error instanceof Error ? error.message : "Could not add URL", "error");
        if (submit) {
          submit.disabled = false;
          submit.textContent = "Add to library";
        }
      }
    });
  }

  function openEditTrackModal(track: Track): void {
    const suggestions = languageSuggestions()
      .map((l) => `<option value="${esc(l.code)}">${esc(l.name)}</option><option value="${esc(l.name)}"></option>`)
      .join("");
    const modal = openModal(
      `${modalHeader("Edit track")}
      <form id="edit-form">
        <div class="modal-body">
          <div class="edit-preview">
            ${coverHtml(track, "cover-md")}
            <div>
              <div class="edit-preview-title">${esc(track.title)}</div>
              <div class="edit-preview-sub">${track.mediaKind === "video" ? "Video" : "Audio"} · ${esc(track.mimeType || "unknown type")}${track.sizeBytes > 0 ? ` · ${formatBytes(track.sizeBytes)}` : ""}</div>
            </div>
          </div>
          <div class="field-grid">
            <label class="field"><span>Title</span>
              <input type="text" id="edit-title" maxlength="200" value="${esc(track.title)}" required>
            </label>
            <label class="field"><span>Artist</span>
              <input type="text" id="edit-artist" maxlength="200" value="${esc(track.artist)}">
            </label>
            <label class="field"><span>Album</span>
              <input type="text" id="edit-album" maxlength="200" value="${esc(track.album)}">
            </label>
            <label class="field"><span>Genre</span>
              <input type="text" id="edit-genre" maxlength="100" value="${esc(track.genre)}" placeholder="e.g. Jazz">
            </label>
            <label class="field"><span>Year</span>
              <input type="number" id="edit-year" min="1000" max="9999" inputmode="numeric" value="${track.year ?? ""}" placeholder="e.g. 2024">
            </label>
            <label class="field"><span>Duration (seconds)</span>
              <input type="number" id="edit-duration" min="1" step="0.1" inputmode="decimal" value="${track.durationSeconds ?? ""}" placeholder="Unknown">
            </label>
          </div>
          <label class="field"><span>Language</span>
            <input type="text" id="edit-language" list="language-options" maxlength="60" value="${esc(track.language ?? "")}" placeholder="Unknown — try en, Japanese, 日本語…" autocomplete="off">
            <datalist id="language-options">${suggestions}</datalist>
            <small>Codes and names are normalized (e.g. <code>en-US</code>, <code>eng</code>, <code>English</code> → <code>en</code>). Leave empty for Unknown Language. Changes recompute auto playlists immediately.</small>
          </label>
          <label class="check-field"><input type="checkbox" id="edit-live" ${track.isLive ? "checked" : ""}><span>Live stream (no fixed duration — excluded from duration playlists)</span></label>
        </div>
        <div class="modal-foot">
          <button type="button" class="btn btn-ghost" data-action="close-modal">Cancel</button>
          <button type="submit" class="btn btn-primary">Save changes</button>
        </div>
      </form>`,
      { label: "Edit track", wide: true },
    );

    modal.querySelector<HTMLFormElement>("#edit-form")?.addEventListener("submit", async (event) => {
      event.preventDefault();
      const get = (id: string): string => modal.querySelector<HTMLInputElement>(`#${id}`)?.value ?? "";
      const yearRaw = get("edit-year").trim();
      const durationRaw = get("edit-duration").trim();
      const languageRaw = get("edit-language").trim();
      await store.updateTrack(track.id, {
        title: get("edit-title"),
        artist: get("edit-artist"),
        album: get("edit-album"),
        genre: get("edit-genre"),
        year: yearRaw ? Number(yearRaw) : null,
        durationSeconds: durationRaw ? Number(durationRaw) : null,
        language: languageRaw,
        isLive: modal.querySelector<HTMLInputElement>("#edit-live")?.checked === true,
      });
      closeModal();
      const normalized = languageRaw ? ` as “${languageLabel(store.getState().tracks.find((t) => t.id === track.id)?.language ?? null)}”` : " as Unknown Language";
      toast(languageRaw ? `Track updated — language saved${normalized}` : "Track updated — auto playlists recomputed", "success");
    });
  }

  function openAddToPlaylistModal(trackId: string): void {
    const state = store.getState();
    const track = state.tracks.find((t) => t.id === trackId);
    if (!track) return;
    const existingRows = state.playlists
      .map((pl) => {
        const already = pl.trackIds.includes(trackId);
        return `<button type="button" class="picker-row" data-action="modal-add-to-playlist" data-playlist="${esc(pl.id)}" data-id="${esc(trackId)}" ${already ? "disabled" : ""}>
          <span class="picker-icon">${icon("list-music", 18)}</span>
          <span class="picker-main"><span class="picker-title">${esc(pl.name)}</span><span class="picker-sub">${pl.trackIds.length} track${pl.trackIds.length === 1 ? "" : "s"}</span></span>
          <span class="picker-cta">${already ? `${icon("check", 16)} Added` : `${icon("plus", 16)} Add`}</span>
        </button>`;
      })
      .join("");

    const modal = openModal(`${modalHeader("Add to playlist")}
      <div class="modal-body">
        <p class="modal-text">Add <strong>${esc(track.title)}</strong> to a manual playlist:</p>
        ${state.playlists.length > 0 ? `<div class="picker-list">${existingRows}</div>` : `<p class="muted">You don't have any manual playlists yet. Create one below.</p>`}
        <form id="quick-playlist-form" class="inline-form">
          <input type="text" id="quick-playlist-name" maxlength="80" placeholder="New playlist name" required autocomplete="off" aria-label="New playlist name">
          <button type="submit" class="btn btn-primary">${icon("plus", 17)}<span>Create & add</span></button>
        </form>
      </div>`, { label: "Add to playlist" });
    modal.dataset.kind = "add-to-playlist";

    modal.querySelector<HTMLFormElement>("#quick-playlist-form")?.addEventListener("submit", async (event) => {
      event.preventDefault();
      const name = modal.querySelector<HTMLInputElement>("#quick-playlist-name")?.value.trim() ?? "";
      if (!name) return;
      const created = await store.createPlaylist(name);
      if (created) {
        await store.addToPlaylist(created.id, [trackId]);
        closeModal();
        toast(`Added to “${created.name}”`, "success");
      }
    });
  }

  function openManualAddTracksModal(playlistId: string): void {
    const state = store.getState();
    const playlist = state.playlists.find((p) => p.id === playlistId);
    if (!playlist) return;
    const inPlaylist = new Set(playlist.trackIds);
    const candidates = state.tracks.filter((t) => !inPlaylist.has(t.id));

    const body =
      candidates.length === 0
        ? `<div class="pad muted">${state.tracks.length === 0 ? "Your library is empty. Add media first." : "Every track in your library is already in this playlist."}</div>`
        : `<div class="picker-list">${candidates
            .map(
              (t) => `<button type="button" class="picker-row" data-action="modal-add-to-playlist" data-playlist="${esc(playlistId)}" data-id="${esc(t.id)}">
                ${coverHtml(t, "cover-sm")}
                <span class="picker-main"><span class="picker-title">${esc(t.title)}</span><span class="picker-sub">${esc(t.artist)} · ${esc(languageLabel(t.language))} · ${formatTime(t.durationSeconds)}</span></span>
                <span class="picker-cta">${icon("plus", 16)} Add</span>
              </button>`,
            )
            .join("")}</div>`;

    const modal = openModal(`${modalHeader(`Add tracks to “${playlist.name}”`)}
      <div class="modal-body">
        <p class="modal-text">${inPlaylist.size} track${inPlaylist.size === 1 ? "" : "s"} in playlist · click a track to add it. Newly added tracks go to the end; you can reorder them afterwards.</p>
        ${body}
      </div>
      <div class="modal-foot"><button type="button" class="btn btn-primary" data-action="close-modal">Done</button></div>`, {
      label: "Add tracks",
      wide: true,
    });
    modal.dataset.kind = "manual-add";
    modal.dataset.playlistId = playlistId;
  }

  function openAutoPinModal(ruleId: string): void {
    const state = store.getState();
    const rule = state.rules.find((r) => r.id === ruleId);
    if (!rule) return;
    const memberIds = new Set(state.memberships[ruleId]?.trackIds ?? []);
    const overrideByTrack = new Map(state.overrides.filter((o) => o.playlistId === ruleId).map((o) => [o.trackId, o.mode]));
    const candidates = state.tracks.filter((t) => !memberIds.has(t.id) || overrideByTrack.get(t.id) === "exclude");

    const body =
      candidates.length === 0
        ? `<div class="pad muted">${state.tracks.length === 0 ? "Your library is empty. Add media first." : "Every track in your library is already in this playlist."}</div>`
        : `<div class="picker-list">${candidates
            .map((t) => {
              const mode = overrideByTrack.get(t.id);
              return `<button type="button" class="picker-row" data-action="modal-pin-in" data-playlist="${esc(ruleId)}" data-id="${esc(t.id)}">
                ${coverHtml(t, "cover-sm")}
                <span class="picker-main"><span class="picker-title">${esc(t.title)} ${mode === "exclude" ? '<span class="badge badge-muted">Pinned out</span>' : ""}</span><span class="picker-sub">${esc(t.artist)} · ${esc(languageLabel(t.language))} · ${formatTime(t.durationSeconds)}</span></span>
                <span class="picker-cta">${icon("pin", 16)} Pin in</span>
              </button>`;
            })
            .join("")}</div>`;

    const modal = openModal(`${modalHeader(`Pin tracks into “${rule.name}”`)}
      <div class="modal-body">
        <p class="modal-text">Pinned tracks are added to this auto playlist even when the rule doesn't match them. Pinning a track that was pinned out switches it to pinned in.</p>
        ${body}
      </div>
      <div class="modal-foot"><button type="button" class="btn btn-primary" data-action="close-modal">Done</button></div>`, {
      label: "Pin tracks",
      wide: true,
    });
    modal.dataset.kind = "auto-pin";
    modal.dataset.playlistId = ruleId;
  }

  // ----- Import -------------------------------------------------------------

  async function refreshStorageText(): Promise<void> {
    const estimate = await store.getStorageEstimate();
    storageText = estimate && estimate.usage > 0 ? `Using ${formatBytes(estimate.usage)} of local storage` : "";
    renderChrome();
  }

  async function importFiles(files: File[]): Promise<void> {
    if (files.length === 0) return;
    const summary = await store.addFiles(files);
    const parts: string[] = [];
    if (summary.added > 0) parts.push(`Added ${summary.added} track${summary.added === 1 ? "" : "s"}`);
    if (summary.duplicates > 0) parts.push(`${summary.duplicates} duplicate${summary.duplicates === 1 ? "" : "s"} skipped`);
    if (summary.failed > 0) parts.push(`${summary.failed} failed`);
    if (parts.length > 0) toast(parts.join(" · "), summary.failed > 0 ? "error" : "success", 4500);
    if (summary.errors.length > 0) toast(summary.errors[0]!, "error", 6000);
    await refreshStorageText();
  }

  // ----- Action handling ----------------------------------------------------

  function playRows(ids: string[], trackId: string): void {
    void player.playFromList(ids, trackId);
  }

  async function handleAction(action: string, el: HTMLElement): Promise<void> {
    const state = store.getState();
    const id = el.dataset.id ?? "";
    const playlistId = el.dataset.playlist ?? "";

    switch (action) {
      case "close-modal":
        closeModal();
        return;
      case "confirm-yes": {
        const fn = pendingConfirm;
        pendingConfirm = null;
        closeModal();
        if (fn) await fn();
        return;
      }

      // --- Playback ---
      case "toggle-play":
        await player.togglePlay();
        return;
      case "prev":
        await player.previous();
        return;
      case "next":
        await player.next();
        return;
      case "toggle-shuffle":
        player.toggleShuffle();
        return;
      case "cycle-repeat":
        player.cycleRepeat();
        return;
      case "toggle-mute":
        player.toggleMute();
        return;
      case "open-now-playing":
        openNowPlaying();
        return;
      case "close-now-playing":
        closeNowPlaying();
        return;
      case "toggle-fullscreen":
        void toggleFullscreen();
        return;
      case "play-row": {
        if (!id) return;
        const queue = currentListQueue.includes(id) ? currentListQueue : [id];
        playRows(queue, id);
        return;
      }
      case "toggle-fav": {
        const track = state.tracks.find((t) => t.id === id);
        if (!track) return;
        const fav = await store.toggleFavorite(id);
        toast(fav ? `Added “${track.title}” to favorites` : `Removed “${track.title}” from favorites`);
        return;
      }
      case "toggle-fav-current": {
        const currentId = player.getSnapshot().currentTrackId;
        if (!currentId) return;
        const fav = await store.toggleFavorite(currentId);
        toast(fav ? "Added to favorites" : "Removed from favorites");
        return;
      }

      // --- Library ---
      case "add-files":
        fileInput.click();
        return;
      case "add-url":
        openAddUrlModal();
        return;
      case "play-all-library": {
        const ids = state.tracks.map((t) => t.id);
        if (ids.length > 0) await player.playAll(ids);
        return;
      }
      case "shuffle-library": {
        const ids = state.tracks.map((t) => t.id);
        if (ids.length > 0) await player.playAll(ids, { shuffle: true });
        return;
      }
      case "edit-track": {
        const track = state.tracks.find((t) => t.id === id);
        if (track) openEditTrackModal(track);
        return;
      }
      case "delete-track": {
        const track = state.tracks.find((t) => t.id === id);
        if (!track) return;
        confirmDialog(
          "Delete track?",
          `“${track.title}” will be removed from your library, every playlist, favorites and history. This cannot be undone.`,
          "Delete track",
          async () => {
            await store.deleteTrack(id);
            toast(`Deleted “${track.title}”`, "success");
          },
        );
        return;
      }
      case "add-to-playlist":
        openAddToPlaylistModal(id);
        return;
      case "modal-add-to-playlist": {
        if (!playlistId || !id) return;
        const added = await store.addToPlaylist(playlistId, [id]);
        const pl = state.playlists.find((p) => p.id === playlistId);
        if (added > 0) toast(`Added to “${pl?.name ?? "playlist"}”`, "success");
        const modal = isModalOpen() ? byId("modal-root").querySelector<HTMLElement>(".modal") : null;
        if (modal?.dataset.kind === "manual-add" && modal.dataset.playlistId === playlistId) {
          // Keep the picker open so several tracks can be added in a row.
          openManualAddTracksModal(playlistId);
        } else {
          closeModal();
        }
        return;
      }
      case "modal-pin-in": {
        if (!playlistId || !id) return;
        await store.setOverride(playlistId, id, "include");
        openAutoPinModal(playlistId);
        return;
      }

      // --- Manual playlists ---
      case "new-playlist":
        openPlaylistNameModal();
        return;
      case "rename-playlist": {
        const pl = state.playlists.find((p) => p.id === id);
        if (pl) openPlaylistNameModal(pl);
        return;
      }
      case "delete-playlist": {
        const pl = state.playlists.find((p) => p.id === id);
        if (!pl) return;
        confirmDialog("Delete playlist?", `“${pl.name}” will be deleted. Tracks stay in your library.`, "Delete playlist", async () => {
          await store.deletePlaylist(id);
          toast(`Deleted “${pl.name}”`, "success");
          if (route.name === "playlist" && route.id === id) location.hash = "#/playlists";
        });
        return;
      }
      case "play-manual":
      case "shuffle-manual": {
        const pl = state.playlists.find((p) => p.id === id);
        if (!pl) return;
        const ids = pl.trackIds.filter((tid) => state.tracks.some((t) => t.id === tid));
        if (ids.length === 0) return;
        if (action === "shuffle-manual") await player.playAll(ids, { shuffle: true });
        else await playerStartWithCurrentShuffle(ids);
        return;
      }
      case "manual-add-tracks":
        openManualAddTracksModal(id);
        return;
      case "move-up":
      case "move-down":
        await store.movePlaylistTrack(playlistId, id, action === "move-up" ? -1 : 1);
        return;
      case "remove-from-playlist":
        await store.removeFromPlaylist(playlistId, id);
        return;

      // --- Auto playlists ---
      case "play-auto":
      case "shuffle-auto": {
        const ids = state.memberships[id]?.trackIds ?? [];
        if (ids.length === 0) return;
        if (action === "shuffle-auto") await player.playAll(ids, { shuffle: true });
        else await playerStartWithCurrentShuffle(ids);
        return;
      }
      case "auto-pin-tracks":
        openAutoPinModal(id);
        return;
      case "pin-out":
        await store.setOverride(playlistId, id, "exclude");
        toast("Track pinned out — the rule will skip it until you remove the pin", "info");
        return;
      case "remove-override":
        await store.removeOverride(playlistId, id);
        toast("Pin removed — track membership is back to the rule", "info");
        return;

      // --- Favorites / history ---
      case "play-favorites":
      case "shuffle-favorites": {
        const ids = state.tracks.filter((t) => t.favorite).map((t) => t.id);
        if (ids.length === 0) return;
        if (action === "shuffle-favorites") await player.playAll(ids, { shuffle: true });
        else await playerStartWithCurrentShuffle(ids);
        return;
      }
      case "clear-history":
        confirmDialog("Clear history?", "All recently played entries will be removed. Your playlists and favorites are not affected.", "Clear history", async () => {
          await store.clearHistory();
          toast("History cleared", "success");
        });
        return;
    }
  }

  /** Play a list from its first track respecting the user's shuffle preference. */
  async function playerStartWithCurrentShuffle(ids: string[]): Promise<void> {
    if (store.getState().settings.shuffle) await player.playAll(ids, { shuffle: true });
    else await player.playAll(ids);
  }

  async function toggleFullscreen(): Promise<void> {
    const npArt = byId("np-art");
    try {
      if (document.fullscreenElement) {
        await document.exitFullscreen();
        return;
      }
      if (typeof npArt.requestFullscreen === "function") {
        await npArt.requestFullscreen({ navigationUI: "hide" });
      } else {
        const webkitVideo = mediaEl as HTMLVideoElement & { webkitEnterFullscreen?: () => void };
        webkitVideo.webkitEnterFullscreen?.();
      }
    } catch {
      toast("Fullscreen is not available in this browser", "info");
    }
  }

  // ----- Event wiring -------------------------------------------------------

  document.addEventListener("click", (event) => {
    const target = event.target;
    if (!(target instanceof Element)) return;
    const actionEl = target.closest<HTMLElement>("[data-action]");
    if (!actionEl) return;
    if ((actionEl as HTMLButtonElement).disabled) return;
    const action = actionEl.dataset.action;
    if (!action) return;
    if (action === "close-modal") event.preventDefault();
    void handleAction(action, actionEl).catch((error) => {
      console.error(error);
      toast(error instanceof Error ? error.message : "Something went wrong", "error");
    });
  });

  document.addEventListener("change", (event) => {
    const target = event.target;
    if (!(target instanceof HTMLInputElement)) return;
    const change = target.dataset.change;
    if (change === "toggle-rule" && target.dataset.id) {
      const ruleId = target.dataset.id;
      void store.setRuleEnabled(ruleId, target.checked).catch((error) => toast(String(error), "error"));
    } else if (change === "toggle-combined") {
      void store
        .setCombinedPlaylists(target.checked)
        .then(() => {
          const w = store.getState().warnings;
          if (w.length > 0) toast(w[0]!, "info", 5000);
        })
        .catch((error) => toast(String(error), "error"));
    }
  });

  document.addEventListener("input", (event) => {
    const target = event.target;
    if (!(target instanceof HTMLInputElement)) return;
    if (target.id === "library-search") {
      searchQuery = target.value;
      renderView();
      return;
    }
    if (target.id === "pb-volume" || target.id === "np-volume") {
      player.setVolume(Number(target.value));
      return;
    }
    if (target.id === "np-seek") {
      const duration = player.getSnapshot().duration;
      if (duration && duration > 0) player.seek((Number(target.value) / 1000) * duration);
    }
  });

  const npSeek = byId<HTMLInputElement>("np-seek");
  npSeek.addEventListener("pointerdown", () => {
    seeking = true;
  });
  window.addEventListener("pointerup", () => {
    seeking = false;
  });
  npSeek.addEventListener("change", () => {
    seeking = false;
  });

  document.addEventListener("keydown", (event) => {
    const target = event.target as HTMLElement | null;
    // Enter/Space on a focused track row plays it.
    if ((event.key === "Enter" || event.key === " ") && target && target.classList.contains("track-row")) {
      event.preventDefault();
      target.click();
      return;
    }
    if (event.defaultPrevented || event.metaKey || event.ctrlKey || event.altKey) return;
    if (isModalOpen()) return;
    if (target && (target.tagName === "INPUT" || target.tagName === "TEXTAREA" || target.tagName === "SELECT" || target.isContentEditable)) {
      return;
    }
    switch (event.key) {
      case " ":
        event.preventDefault();
        void player.togglePlay();
        break;
      case "ArrowRight":
        player.seekBy(5);
        break;
      case "ArrowLeft":
        player.seekBy(-5);
        break;
      case "ArrowUp":
        event.preventDefault();
        player.setVolume(player.getSnapshot().volume + 0.05);
        break;
      case "ArrowDown":
        event.preventDefault();
        player.setVolume(player.getSnapshot().volume - 0.05);
        break;
      case "m":
      case "M":
        player.toggleMute();
        break;
      case "s":
      case "S":
        player.toggleShuffle();
        break;
      case "r":
      case "R":
        player.cycleRepeat();
        break;
      case "f":
      case "F": {
        const currentId = player.getSnapshot().currentTrackId;
        if (currentId) void store.toggleFavorite(currentId).catch(() => undefined);
        break;
      }
      case "Escape":
        if (nowPlayingOpen) closeNowPlaying();
        break;
    }
  });

  fileInput.addEventListener("change", () => {
    const files = Array.from(fileInput.files ?? []);
    fileInput.value = "";
    void importFiles(files);
  });

  // Drag & drop files anywhere onto the window.
  window.addEventListener("dragover", (event) => {
    if (event.dataTransfer && Array.from(event.dataTransfer.types).includes("Files")) event.preventDefault();
  });
  window.addEventListener("drop", (event) => {
    const files = event.dataTransfer?.files;
    if (!files || files.length === 0) return;
    event.preventDefault();
    void importFiles(Array.from(files));
  });

  document.addEventListener("fullscreenchange", () => {
    syncPlayerUI(player.getSnapshot());
  });

  window.addEventListener("hashchange", () => {
    const next = parseRoute(location.hash);
    route = next;
    closeModal();
    if (next.name !== "library") searchQuery = "";
    renderChrome();
    renderView();
    view.scrollTop = 0;
    window.scrollTo({ top: 0 });
  });

  // ----- Store / player subscriptions --------------------------------------

  store.subscribe((state) => {
    renderChrome();
    renderView();
    syncPlayerUI(player.getSnapshot());
  });

  player.subscribe((snapshot) => {
    lastSnapshot = snapshot;
    rowPlaybackState = { currentTrackId: snapshot.currentTrackId, playing: snapshot.playing };
    syncPlayerUI(snapshot);
    syncRowStates(snapshot);
  });

  // ----- Initial paint ------------------------------------------------------

  rowPlaybackState = { currentTrackId: lastSnapshot.currentTrackId, playing: lastSnapshot.playing };
  renderAll();
  void refreshStorageText();
  window.setTimeout(() => {
    // Restore scroll/none & refresh relative timestamps once a minute while history is visible.
    window.setInterval(() => {
      if (route.name === "history" && !isModalOpen() && document.visibilityState === "visible") renderView();
    }, 60000);
  }, 0);
}
