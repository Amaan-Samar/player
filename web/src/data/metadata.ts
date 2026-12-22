/** Metadata extraction pipeline for the web app: tags, duration probe, cover art, language, dedupe keys. */

import { parseBlob, type IAudioMetadata } from "music-metadata";
import { normalizeLanguage } from "../core/language.ts";
import { titleFromFilename } from "../core/format.ts";
import type { MediaKind } from "../core/models.ts";

export interface ExtractedFileMetadata {
  title: string;
  artist: string;
  album: string;
  genre: string;
  year: number | null;
  durationSeconds: number | null;
  isLive: boolean;
  language: string | null;
  coverDataUrl: string | null;
  mediaKind: MediaKind;
  mimeType: string;
}

const VIDEO_EXTENSIONS = new Set(["mp4", "m4v", "webm", "mov", "mkv", "ogv", "avi", "3gp"]);
const AUDIO_EXTENSIONS = new Set(["mp3", "m4a", "aac", "flac", "wav", "ogg", "oga", "opus", "weba", "aiff", "aif", "wma"]);

const MIME_BY_EXTENSION: Record<string, string> = {
  mp3: "audio/mpeg",
  m4a: "audio/mp4",
  aac: "audio/aac",
  flac: "audio/flac",
  wav: "audio/wav",
  ogg: "audio/ogg",
  oga: "audio/ogg",
  opus: "audio/ogg",
  weba: "audio/webm",
  mp4: "video/mp4",
  m4v: "video/mp4",
  webm: "video/webm",
  mov: "video/quicktime",
  mkv: "video/x-matroska",
  ogv: "video/ogg",
};

function extensionOf(name: string): string {
  const idx = name.lastIndexOf(".");
  return idx === -1 ? "" : name.slice(idx + 1).toLowerCase();
}

export function detectMediaKind(file: { name: string; type?: string }): MediaKind {
  const type = (file.type ?? "").toLowerCase();
  if (type.startsWith("video/")) return "video";
  if (type.startsWith("audio/")) return "audio";
  const ext = extensionOf(file.name);
  if (VIDEO_EXTENSIONS.has(ext)) return "video";
  if (AUDIO_EXTENSIONS.has(ext)) return "audio";
  return "audio";
}

function guessMime(file: { name: string; type?: string }): string {
  if (file.type) return file.type;
  return MIME_BY_EXTENSION[extensionOf(file.name)] ?? "application/octet-stream";
}

function hex(buffer: ArrayBuffer): string {
  return Array.from(new Uint8Array(buffer))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

async function sha256Hex(data: ArrayBuffer): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", data);
  return hex(digest);
}

/**
 * Stable dedupe key for a local file. Files up to 8 MB are hashed completely;
 * larger files are fingerprinted from the first 4 MB + last 4 MB + byte size
 * (avoids loading multi-gigabyte videos into memory).
 */
export async function computeFileDedupeKey(file: File): Promise<string> {
  const FULL_HASH_LIMIT = 8 * 1024 * 1024;
  const CHUNK = 4 * 1024 * 1024;
  if (file.size <= FULL_HASH_LIMIT) {
    const hash = await sha256Hex(await file.arrayBuffer());
    return `sha256:${hash}`;
  }
  const head = await file.slice(0, CHUNK).arrayBuffer();
  const tail = await file.slice(Math.max(0, file.size - CHUNK)).arrayBuffer();
  const sizeBytes = new TextEncoder().encode(`:${file.size}:`);
  const combined = new Uint8Array(head.byteLength + sizeBytes.byteLength + tail.byteLength);
  combined.set(new Uint8Array(head), 0);
  combined.set(sizeBytes, head.byteLength);
  combined.set(new Uint8Array(tail), head.byteLength + sizeBytes.byteLength);
  return `sha256-partial:${await sha256Hex(combined.buffer)}`;
}

/** Normalized URL used as dedupe key for remote tracks; null when invalid or not http(s). */
export function normalizeUrlKey(raw: string): string | null {
  try {
    const url = new URL(raw.trim());
    if (url.protocol !== "http:" && url.protocol !== "https:") return null;
    url.hash = "";
    return url.href;
  } catch {
    return null;
  }
}

function blobToDataUrl(blob: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result));
    reader.onerror = () => reject(reader.error ?? new Error("Failed to read image"));
    reader.readAsDataURL(blob);
  });
}

/** Downscale cover art to at most `maxSize` px (JPEG) so it fits comfortably in IndexedDB. */
async function imageToCoverDataUrl(blob: Blob, maxSize = 512): Promise<string> {
  try {
    if (typeof createImageBitmap !== "function") return await blobToDataUrl(blob);
    const bitmap = await createImageBitmap(blob);
    const scale = Math.min(1, maxSize / Math.max(bitmap.width, bitmap.height));
    const width = Math.max(1, Math.round(bitmap.width * scale));
    const height = Math.max(1, Math.round(bitmap.height * scale));
    const canvas = document.createElement("canvas");
    canvas.width = width;
    canvas.height = height;
    const ctx = canvas.getContext("2d");
    if (!ctx) {
      bitmap.close();
      return await blobToDataUrl(blob);
    }
    ctx.fillStyle = "#18181b";
    ctx.fillRect(0, 0, width, height);
    ctx.drawImage(bitmap, 0, 0, width, height);
    bitmap.close();
    return canvas.toDataURL("image/jpeg", 0.85);
  } catch {
    try {
      return await blobToDataUrl(blob);
    } catch {
      return "";
    }
  }
}

export interface DurationProbe {
  durationSeconds: number | null;
  isLive: boolean;
}

/**
 * Probe duration by letting the browser's media stack load the metadata.
 * Works for blob: URLs and CORS-less remote URLs (metadata load does not need CORS).
 */
export function probeMediaDuration(src: string, timeoutMs = 8000): Promise<DurationProbe> {
  return new Promise((resolve) => {
    const el = document.createElement("video");
    el.preload = "metadata";
    el.muted = true;
    let settled = false;
    const finish = (result: DurationProbe): void => {
      if (settled) return;
      settled = true;
      window.clearTimeout(timer);
      el.removeEventListener("loadedmetadata", onLoaded);
      el.removeEventListener("error", onError);
      el.removeAttribute("src");
      try {
        el.load();
      } catch {
        /* ignore */
      }
      resolve(result);
    };
    const onLoaded = (): void => {
      const d = el.duration;
      if (d === Number.POSITIVE_INFINITY) finish({ durationSeconds: null, isLive: true });
      else if (Number.isFinite(d) && d > 0) finish({ durationSeconds: Math.round(d * 1000) / 1000, isLive: false });
      else finish({ durationSeconds: null, isLive: false });
    };
    const onError = (): void => finish({ durationSeconds: null, isLive: false });
    const timer = window.setTimeout(() => finish({ durationSeconds: null, isLive: false }), timeoutMs);
    el.addEventListener("loadedmetadata", onLoaded);
    el.addEventListener("error", onError);
    el.src = src;
  });
}

function extractRawLanguage(meta: IAudioMetadata): string | null {
  const commonLang = (meta.common as { language?: unknown }).language;
  if (typeof commonLang === "string" && commonLang.trim().length > 0) return commonLang;

  // Fall back to scanning native tags (ID3 TLAN, Vorbis LANGUAGE, MP4 language atoms).
  const native = meta.native as Record<string, Array<{ id: string; value: unknown }>> | undefined;
  if (!native) return null;
  for (const tags of Object.values(native)) {
    if (!Array.isArray(tags)) continue;
    for (const tag of tags) {
      const id = String(tag.id ?? "").toLowerCase();
      if (id === "tlan" || id === "language" || id.endsWith(":language")) {
        const value = Array.isArray(tag.value) ? tag.value[0] : tag.value;
        if (typeof value === "string" && value.trim().length > 0) return value;
      }
    }
  }
  return null;
}

/** Extract tags + duration + cover + language from a user-selected audio/video file. */
export async function extractFileMetadata(file: File): Promise<ExtractedFileMetadata> {
  let meta: IAudioMetadata | null = null;
  try {
    meta = await parseBlob(file, { duration: false, skipCovers: false });
  } catch {
    meta = null; // unsupported container or corrupt tags: still import with defaults
  }

  // Duration: prefer the browser's media stack (authoritative), fall back to music-metadata.
  const objectUrl = URL.createObjectURL(file);
  let probe: DurationProbe = { durationSeconds: null, isLive: false };
  try {
    probe = await probeMediaDuration(objectUrl);
  } finally {
    URL.revokeObjectURL(objectUrl);
  }
  let durationSeconds = probe.durationSeconds;
  if (durationSeconds === null && !probe.isLive && meta) {
    const d = meta.format.duration;
    if (typeof d === "number" && Number.isFinite(d) && d > 0) durationSeconds = Math.round(d * 1000) / 1000;
  }

  const common = meta?.common;
  const title = common?.title?.trim() || titleFromFilename(file.name);
  const artists = common?.artists?.filter((a) => typeof a === "string" && a.trim().length > 0) ?? [];
  const artist = common?.artist?.trim() || artists.join(", ") || "";

  let language: string | null = null;
  if (meta) language = normalizeLanguage(extractRawLanguage(meta));

  let coverDataUrl: string | null = null;
  const picture = common?.picture?.[0];
  if (picture && picture.data && picture.data.length > 0) {
    const bytes = picture.data instanceof Uint8Array ? picture.data : new Uint8Array(picture.data as ArrayLike<number>);
    // Copy into a fresh ArrayBuffer-backed view (music-metadata may return a Buffer slice).
    const copy = new Uint8Array(bytes.byteLength);
    copy.set(bytes);
    const blob = new Blob([copy], { type: picture.format || "image/jpeg" });
    const dataUrl = await imageToCoverDataUrl(blob);
    coverDataUrl = dataUrl.length > 0 ? dataUrl : null;
  }

  const genre = common?.genres?.filter((g) => typeof g === "string" && g.trim().length > 0).join(", ") ?? "";
  const year = typeof common?.year === "number" && Number.isFinite(common.year) ? common.year : null;

  return {
    title,
    artist,
    album: common?.album?.trim() ?? "",
    genre: genre.trim(),
    year,
    durationSeconds: probe.isLive ? null : durationSeconds,
    isLive: probe.isLive,
    language,
    coverDataUrl,
    mediaKind: detectMediaKind(file),
    mimeType: guessMime(file),
  };
}
