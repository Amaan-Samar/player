/**
 * Pure playback-queue logic: shuffle, repeat and next/previous decisions.
 * No DOM or storage dependencies so it can be unit tested in Node.
 */

import type { RepeatMode } from "./models.ts";

export type Rng = () => number;

export interface QueueState {
  /** Original (unshuffled) track order. */
  order: string[];
  /** Active shuffled permutation when shuffle is on, otherwise null. */
  shuffledOrder: string[] | null;
  shuffle: boolean;
  repeat: RepeatMode;
  currentId: string | null;
}

export type QueueAdvance = { type: "play"; trackId: string } | { type: "stop" };
export type QueuePrevious = { type: "play"; trackId: string } | { type: "none" };

export const EMPTY_QUEUE: QueueState = {
  order: [],
  shuffledOrder: null,
  shuffle: false,
  repeat: "off",
  currentId: null,
};

/** Fisher–Yates shuffle; deterministic for a given rng. */
export function fisherYates(items: readonly string[], rng: Rng = Math.random): string[] {
  const result = [...items];
  for (let i = result.length - 1; i > 0; i--) {
    const j = Math.floor(rng() * (i + 1));
    const tmp = result[i];
    result[i] = result[j];
    result[j] = tmp;
  }
  return result;
}

/** Shuffle while keeping the current track at position 0 so it keeps playing. */
export function shuffleKeepingCurrentFirst(
  order: readonly string[],
  currentId: string | null,
  rng: Rng = Math.random,
): string[] {
  const shuffled = fisherYates(order, rng);
  if (currentId !== null && order.includes(currentId)) {
    const rest = shuffled.filter((id) => id !== currentId);
    return [currentId, ...rest];
  }
  return shuffled;
}

/** The order in which next/previous traverse the queue right now. */
export function activeOrder(state: QueueState): string[] {
  return state.shuffle && state.shuffledOrder ? state.shuffledOrder : state.order;
}

export interface CreateQueueOptions {
  shuffle?: boolean;
  repeat?: RepeatMode;
  rng?: Rng;
}

/** Build a new queue and select the starting track. */
export function createQueue(trackIds: readonly string[], startIndex: number, options: CreateQueueOptions = {}): QueueState {
  const order = [...trackIds];
  const shuffle = options.shuffle ?? false;
  const repeat = options.repeat ?? "off";
  const rng = options.rng ?? Math.random;

  let currentId: string | null = null;
  if (order.length > 0) {
    const idx = Math.min(Math.max(Math.trunc(startIndex), 0), order.length - 1);
    currentId = order[idx];
  }
  const shuffledOrder = shuffle ? shuffleKeepingCurrentFirst(order, currentId, rng) : null;
  return { order, shuffledOrder, shuffle, repeat, currentId };
}

/** Toggle shuffle; turning it on keeps the current track first, turning it off restores the base order. */
export function withShuffle(state: QueueState, shuffle: boolean, rng: Rng = Math.random): QueueState {
  if (shuffle === state.shuffle) return state;
  if (!shuffle) return { ...state, shuffle: false, shuffledOrder: null };
  return { ...state, shuffle: true, shuffledOrder: shuffleKeepingCurrentFirst(state.order, state.currentId, rng) };
}

export function withRepeat(state: QueueState, repeat: RepeatMode): QueueState {
  return state.repeat === repeat ? state : { ...state, repeat };
}

/** Select a specific track (must exist in the queue). */
export function withCurrent(state: QueueState, trackId: string | null): QueueState {
  return state.currentId === trackId ? state : { ...state, currentId: trackId };
}

/**
 * Decide what to play next.
 * `auto` = the current track ended naturally (repeat-one replays it);
 * `auto: false` = the user pressed Next (repeat-one behaves like repeat-all/off).
 */
export function nextTrack(state: QueueState, auto: boolean): QueueAdvance {
  const order = activeOrder(state);
  if (state.currentId === null) {
    return order.length > 0 ? { type: "play", trackId: order[0] } : { type: "stop" };
  }
  if (auto && state.repeat === "one") {
    return { type: "play", trackId: state.currentId };
  }
  const idx = order.indexOf(state.currentId);
  const nextIdx = idx + 1; // idx === -1 → start from the first track
  if (nextIdx < order.length) return { type: "play", trackId: order[nextIdx] };
  if (state.repeat === "all" && order.length > 0) return { type: "play", trackId: order[0] };
  return { type: "stop" };
}

/** Decide what to play when the user presses Previous. */
export function previousTrack(state: QueueState): QueuePrevious {
  const order = activeOrder(state);
  if (state.currentId === null) return { type: "none" };
  const idx = order.indexOf(state.currentId);
  if (idx > 0) return { type: "play", trackId: order[idx - 1] };
  if (idx === 0 && state.repeat === "all" && order.length > 0) {
    return { type: "play", trackId: order[order.length - 1] };
  }
  return { type: "none" };
}

/**
 * Remove a track from the queue (e.g. it was deleted from the library).
 * If it was the current track, currentId becomes null so the caller can stop playback.
 */
export function removeTrackFromQueue(state: QueueState, trackId: string): QueueState {
  const order = state.order.filter((id) => id !== trackId);
  const shuffledOrder = state.shuffledOrder ? state.shuffledOrder.filter((id) => id !== trackId) : null;
  const currentId = state.currentId === trackId ? null : state.currentId;
  return { ...state, order, shuffledOrder, currentId };
}

/** Replace the queue contents (e.g. when the source playlist changes), keeping shuffle/repeat settings. */
export function replaceQueue(
  state: QueueState,
  trackIds: readonly string[],
  startIndex: number,
  rng: Rng = Math.random,
): QueueState {
  return createQueue(trackIds, startIndex, { shuffle: state.shuffle, repeat: state.repeat, rng });
}
