import {
  ancestorsOf,
  placed,
  setCollapsed,
  splitsPair,
  type Change,
  type Op,
  type Outline,
  type Placed,
} from "./outline";
import { clockTime, dayKey, shortDate } from "./thread";

export type RecentKind =
  | "created"
  | "renamed"
  | "completed"
  | "reopened"
  | "commented"
  | "comment_edited";

export type Recent = { id: number; kind: RecentKind; at: string; via: "app" | "mcp" | null };

export type CommentHit = { id: number; comment: string };

export type Part = { text: string; match: boolean };

export type When = "Today" | "Yesterday" | "This week" | "Earlier";

export type RecentRow = { key: string; item: Recent };

export type RecentGroup = { label: When; rows: RecentRow[] };

const VERBS: Record<RecentKind, string> = {
  created: "added",
  renamed: "renamed",
  completed: "completed",
  reopened: "reopened",
  commented: "commented",
  comment_edited: "edited a comment",
};

const WHENS: readonly When[] = ["Today", "Yesterday", "This week", "Earlier"];

const DAY_MS = 24 * 60 * 60 * 1000;

const EXCERPT_BEFORE = 15;

const EXCERPT_LENGTH = 50;

function fold(text: string) {
  let lower = "";
  const from: number[] = [];
  const to: number[] = [];
  let at = 0;
  for (const char of text) {
    const low = char.toLowerCase();
    for (let i = 0; i < low.length; i++) {
      from.push(at);
      to.push(at + char.length);
    }
    lower += low;
    at += char.length;
  }
  return { lower, from, to };
}

export function wordsOf(query: string): string[] {
  return query
    .trim()
    .split(/\s+/)
    .filter(Boolean)
    .map((word) => fold(word).lower);
}

export function marked(text: string, words: readonly string[]): Part[] {
  const { lower, from, to } = fold(text);
  const hit = Array.from({ length: text.length }, () => false);
  for (const word of words) {
    for (let i = lower.indexOf(word); i >= 0; i = lower.indexOf(word, i + 1)) {
      for (let j = from[i]; j < to[i + word.length - 1]; j++) hit[j] = true;
    }
  }
  const parts: Part[] = [];
  for (let i = 0; i < text.length; i++) {
    const last = parts.at(-1);
    if (last && last.match === hit[i]) last.text += text[i];
    else parts.push({ text: text[i], match: hit[i] });
  }
  return parts;
}

export function findTodos(outline: Outline, query: string, recent: readonly string[]): Placed[] {
  const words = wordsOf(query);
  if (words.length === 0) return [];
  const folded = new Map<string, string>();
  const lowerOf = (key: string) => {
    let lower = folded.get(key);
    if (lower === undefined) {
      lower = fold(outline[key].title).lower;
      folded.set(key, lower);
    }
    return lower;
  };
  const rank = new Map(recent.map((key, index) => [key, index]));
  return placed(outline)
    .flatMap(({ key, ancestors }, order) => {
      const inTitle = words.filter((word) => lowerOf(key).includes(word)).length;
      const found = words.every(
        (word) =>
          lowerOf(key).includes(word) || ancestors.some((above) => lowerOf(above).includes(word)),
      );
      if (!found) return [];
      const done = outline[key].done;
      return [{ key, ancestors, order, inTitle, done, rank: rank.get(key) ?? recent.length }];
    })
    .sort(
      (a, b) =>
        Number(a.done) - Number(b.done) ||
        b.inTitle - a.inTitle ||
        a.rank - b.rank ||
        a.order - b.order,
    )
    .map(({ key, ancestors }) => ({ key, ancestors }));
}

function daysAgo(at: Date, now: Date, timeZone?: string) {
  return Math.round(
    (Date.parse(dayKey(now, timeZone)) - Date.parse(dayKey(at, timeZone))) / DAY_MS,
  );
}

export function whenOf(at: Date, now: Date, timeZone?: string): When {
  const ago = daysAgo(at, now, timeZone);
  if (ago <= 0) return "Today";
  if (ago === 1) return "Yesterday";
  return ago <= 6 ? "This week" : "Earlier";
}

export function recentByKey(
  items: readonly Recent[],
  keyOf: (id: number) => string | null,
): Map<string, Recent> {
  const found = new Map<string, Recent>();
  for (const item of items) {
    const key = keyOf(item.id);
    if (key !== null && !found.has(key)) found.set(key, item);
  }
  return found;
}

export function recentGroups(
  items: readonly Recent[],
  keyOf: (id: number) => string | null,
  outline: Outline,
  onlyOpen: boolean,
  now: Date,
  timeZone?: string,
): RecentGroup[] {
  const groups = new Map<When, RecentRow[]>(WHENS.map((when) => [when, []]));
  for (const item of items) {
    const key = keyOf(item.id);
    if (key === null || !outline[key] || (onlyOpen && outline[key].done)) continue;
    groups.get(whenOf(new Date(item.at), now, timeZone))!.push({ key, item });
  }
  return [...groups]
    .filter(([, rows]) => rows.length > 0)
    .map(([label, rows]) => ({ label, rows }));
}

export function phraseOf(
  { kind, via, at }: Recent,
  now: Date,
  withDay: boolean,
  timeZone?: string,
): string {
  const verb = via === "mcp" ? `Claude ${VERBS[kind]}` : VERBS[kind];
  const date = new Date(at);
  const when = whenOf(date, now, timeZone);
  if (when === "Today" || when === "Yesterday") {
    const day = withDay ? ` ${when.toLowerCase()}` : "";
    return `${verb}${day} at ${clockTime(date, timeZone)}`;
  }
  if (when === "This week")
    return `${verb} on ${new Intl.DateTimeFormat("en-US", { timeZone, weekday: "long" }).format(date)}`;
  return `${verb} on ${shortDate(date, now, timeZone)}`;
}

export function excerpt(comment: string, query: string): string {
  const text = comment.replace(/\s+/g, " ").trim();
  const { lower, from, to } = fold(text);
  const needle = fold(query.trim().replace(/\s+/g, " ")).lower;
  const hit = needle === "" ? -1 : lower.indexOf(needle);
  const at = hit < 0 ? 0 : from[hit];
  const after = hit < 0 ? 0 : to[hit + needle.length - 1];
  let start = Math.max(0, Math.min(at - EXCERPT_BEFORE, text.length - EXCERPT_LENGTH));
  let end = Math.min(text.length, Math.max(start + EXCERPT_LENGTH, after));
  if (splitsPair(text, start)) start -= 1;
  if (splitsPair(text, end)) end += 1;
  return `${start > 0 ? "…" : ""}${text.slice(start, end)}${end < text.length ? "…" : ""}`;
}

export function expandTo(outline: Outline, key: string): Change | null {
  let next = outline;
  const ops: Op[] = [];
  for (const above of ancestorsOf(outline, key)) {
    const step = setCollapsed(next, above, false);
    if (!step) continue;
    next = step.outline;
    ops.push(...step.ops);
  }
  return ops.length === 0 ? null : { outline: next, ops };
}

export function hiddenAsDone(outline: Outline, key: string) {
  return [...ancestorsOf(outline, key), key].some((at) => outline[at].done);
}

export function statusOf(
  query: string,
  shown: number,
  recent: { loaded: boolean; failed: boolean },
  comments: { hits: readonly CommentHit[] | null } | null,
): string | null {
  if (query === "") return !recent.loaded && recent.failed ? "Couldn't load recent work." : null;
  if (comments === null) return null;
  if (comments.hits === null) return "Couldn't search comments.";
  return shown === 0 ? "No matches." : null;
}
