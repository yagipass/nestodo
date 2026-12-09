import { describe, expect, it } from "vite-plus/test";
import { clampThreadWidth, maxThreadWidth, threadWidthOf } from "./thread-width";

describe("clampThreadWidth", () => {
  it("leaves the outline 360px however wide the comments are dragged, so the todos stay usable beside them", () => {
    expect(clampThreadWidth(2000, 1440)).toBe(1080);
    expect(maxThreadWidth(1440)).toBe(1080);
  });

  it("keeps the comments 320px wide however narrow they are dragged, so the composer stays usable", () => {
    expect(clampThreadWidth(100, 1440)).toBe(320);
  });

  it("narrows a width saved in a wider window to fit this one, so the comments never cover the todos", () => {
    expect(clampThreadWidth(900, 1000)).toBe(640);
  });

  it("keeps a width that fits as it was dragged, in whole pixels", () => {
    expect(clampThreadWidth(512.6, 1440)).toBe(513);
  });
});

describe("threadWidthOf", () => {
  it("opens the comments at the width saved last time", () => {
    expect(threadWidthOf("560")).toBe(560);
  });

  it("opens the comments at 420px when no width was saved or the saved one is unusable", () => {
    expect(threadWidthOf(undefined)).toBe(420);
    expect(threadWidthOf("")).toBe(420);
    expect(threadWidthOf("wide")).toBe(420);
    expect(threadWidthOf("100")).toBe(420);
    expect(threadWidthOf("480.5")).toBe(420);
  });
});
