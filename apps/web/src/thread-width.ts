export const THREAD_WIDTH_COOKIE = "comments-width";

export const DEFAULT_THREAD_WIDTH = 420;

export const MIN_THREAD_WIDTH = 320;

export const MIN_OUTLINE_WIDTH = 360;

export function threadWidthOf(value: string | undefined): number {
  const width = Number(value);
  return Number.isInteger(width) && width >= MIN_THREAD_WIDTH ? width : DEFAULT_THREAD_WIDTH;
}

export function maxThreadWidth(viewport: number): number {
  return Math.max(MIN_THREAD_WIDTH, Math.floor(viewport - MIN_OUTLINE_WIDTH));
}

export function clampThreadWidth(width: number, viewport: number): number {
  return Math.min(Math.max(Math.round(width), MIN_THREAD_WIDTH), maxThreadWidth(viewport));
}
