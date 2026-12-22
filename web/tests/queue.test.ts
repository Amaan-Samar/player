import { test } from "node:test";
import assert from "node:assert/strict";
import {
  EMPTY_QUEUE,
  activeOrder,
  createQueue,
  fisherYates,
  nextTrack,
  previousTrack,
  removeTrackFromQueue,
  replaceQueue,
  shuffleKeepingCurrentFirst,
  withCurrent,
  withRepeat,
  withShuffle,
} from "../src/core/queue.ts";

const seq = (values: number[]) => {
  let i = 0;
  return () => values[i++ % values.length]!;
};

test("fisherYates is deterministic for a given rng and returns a permutation", () => {
  assert.deepEqual(fisherYates(["a", "b", "c", "d"], () => 0), ["b", "c", "d", "a"]);
  assert.deepEqual(fisherYates(["a", "b", "c", "d"], () => 0.999999), ["a", "b", "c", "d"]);
  const shuffled = fisherYates(["a", "b", "c", "d", "e"], seq([0.1, 0.7, 0.3, 0.9]));
  assert.deepEqual([...shuffled].sort(), ["a", "b", "c", "d", "e"]);
  assert.equal(shuffled.length, 5);
});

test("createQueue selects the starting track", () => {
  const q = createQueue(["a", "b", "c"], 1);
  assert.equal(q.currentId, "b");
  assert.deepEqual(activeOrder(q), ["a", "b", "c"]);
  assert.equal(q.shuffle, false);
  assert.equal(q.repeat, "off");
  // clamps out-of-range starts
  assert.equal(createQueue(["a", "b"], 99).currentId, "b");
  assert.equal(createQueue(["a", "b"], -5).currentId, "a");
  assert.equal(createQueue([], 0).currentId, null);
});

test("toggling shuffle keeps the current track first and restore returns original order", () => {
  const q = createQueue(["a", "b", "c", "d", "e"], 2, { repeat: "all" });
  const on = withShuffle(q, true, () => 0);
  assert.equal(on.shuffle, true);
  assert.equal(on.currentId, "c");
  assert.equal(activeOrder(on)[0], "c");
  assert.equal(activeOrder(on).length, 5);
  assert.deepEqual([...activeOrder(on)].sort(), ["a", "b", "c", "d", "e"]);
  // idempotent
  assert.equal(withShuffle(on, true), on);
  const off = withShuffle(on, false);
  assert.deepEqual(activeOrder(off), ["a", "b", "c", "d", "e"]);
  assert.equal(off.shuffledOrder, null);
});

test("shuffleKeepingCurrentFirst with null current returns plain shuffle", () => {
  assert.deepEqual(shuffleKeepingCurrentFirst(["a", "b", "c"], null, () => 0), ["b", "c", "a"]);
  assert.deepEqual(shuffleKeepingCurrentFirst(["a", "b", "c"], "zzz", () => 0), ["b", "c", "a"]);
});

test("next/previous with repeat off", () => {
  let q = createQueue(["a", "b", "c"], 0);
  assert.deepEqual(nextTrack(q, true), { type: "play", trackId: "b" });
  q = withCurrent(q, "b");
  assert.deepEqual(nextTrack(q, false), { type: "play", trackId: "c" });
  q = withCurrent(q, "c");
  assert.deepEqual(nextTrack(q, true), { type: "stop" });
  assert.deepEqual(previousTrack(q), { type: "play", trackId: "b" });
  q = withCurrent(q, "a");
  assert.deepEqual(previousTrack(q), { type: "none" });
});

test("next/previous with repeat all wrap around", () => {
  let q = createQueue(["a", "b", "c"], 2, { repeat: "all" });
  assert.deepEqual(nextTrack(q, true), { type: "play", trackId: "a" });
  assert.deepEqual(previousTrack(q), { type: "play", trackId: "b" });
  q = withCurrent(q, "a");
  assert.deepEqual(previousTrack(q), { type: "play", trackId: "c" });
});

test("repeat one replays on natural end but manual next advances", () => {
  const q = createQueue(["a", "b", "c"], 1, { repeat: "one" });
  assert.deepEqual(nextTrack(q, true), { type: "play", trackId: "b" });
  assert.deepEqual(nextTrack(q, false), { type: "play", trackId: "c" });
  const atEnd = withCurrent(q, "c");
  // repeat one at the end: manual next stops (no wraparound)
  assert.deepEqual(nextTrack(atEnd, false), { type: "stop" });
  assert.deepEqual(nextTrack(atEnd, true), { type: "play", trackId: "c" });
  // single-track queue with repeat one always replays
  const single = createQueue(["x"], 0, { repeat: "one" });
  assert.deepEqual(nextTrack(single, true), { type: "play", trackId: "x" });
});

test("next traverses the shuffled order when shuffle is on", () => {
  const q = withShuffle(createQueue(["a", "b", "c", "d", "e"], 2), true, () => 0);
  const order = activeOrder(q);
  const first = nextTrack(q, true);
  assert.deepEqual(first, { type: "play", trackId: order[1] });
  const atLast = withCurrent(q, order[order.length - 1]!);
  assert.deepEqual(nextTrack(atLast, true), { type: "stop" });
  const wrapping = withRepeat(atLast, "all");
  assert.deepEqual(nextTrack(wrapping, true), { type: "play", trackId: order[0] });
});

test("next from an empty current selection starts the first track", () => {
  assert.deepEqual(nextTrack(EMPTY_QUEUE, true), { type: "stop" });
  const q = { ...EMPTY_QUEUE, order: ["a", "b"] };
  assert.deepEqual(nextTrack(q, true), { type: "play", trackId: "a" });
  assert.deepEqual(previousTrack(q), { type: "none" });
});

test("removeTrackFromQueue drops the track everywhere and clears currentId if needed", () => {
  const q = withShuffle(createQueue(["a", "b", "c", "d"], 1), true, () => 0.4);
  const removed = removeTrackFromQueue(q, "b");
  assert.equal(removed.currentId, null);
  assert.deepEqual(removed.order, ["a", "c", "d"]);
  assert.deepEqual([...activeOrder(removed)].sort(), ["a", "c", "d"]);
  const removedOther = removeTrackFromQueue(q, "d");
  assert.equal(removedOther.currentId, "b");
  assert.deepEqual(removedOther.order, ["a", "b", "c"]);
  assert.ok(!activeOrder(removedOther).includes("d"));
});

test("replaceQueue keeps shuffle and repeat settings", () => {
  const q = withRepeat(withShuffle(createQueue(["a", "b"], 0), true, () => 0), "all");
  const next = replaceQueue(q, ["x", "y", "z"], 1, () => 0);
  assert.equal(next.repeat, "all");
  assert.equal(next.shuffle, true);
  assert.equal(next.currentId, "y");
  assert.equal(activeOrder(next)[0], "y");
  assert.deepEqual([...activeOrder(next)].sort(), ["x", "y", "z"]);
});
