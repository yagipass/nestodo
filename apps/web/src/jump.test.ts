import { describe, expect, it } from "vite-plus/test";
import {
  excerpt,
  expandTo,
  findTodos,
  hiddenAsDone,
  marked,
  phraseOf,
  recentGroups,
  statusOf,
  whenOf,
  type Recent,
} from "./jump";
import { applyOps, fromTodos, sameOutline, setCollapsed, undoFor, visibleRows } from "./outline";

function todo(
  id: number,
  title: string,
  parentId: number | null = null,
  extra: { done?: boolean; collapsed?: boolean } = {},
) {
  return {
    id,
    title,
    icon: null,
    commentCount: 0,
    parentId,
    completedAt: extra.done ? "2026-12-01 09:00:00" : null,
    collapsed: extra.collapsed ?? false,
  };
}

const family = fromTodos([
  todo(1, "Kids"),
  todo(2, "Yuto", 1, { collapsed: true }),
  todo(3, "Dentist appointment", 2),
  todo(4, "Winter course", 2),
  todo(5, "Bike brakes", 2, { done: true }),
  todo(6, "Home"),
  todo(7, "Dentist for me", 6),
]);

const keys = (found: { key: string }[]) => found.map((result) => result.key);

describe("findTodos", () => {
  it("finds a todo by words spread over its title and the titles above it, so a deep todo can be found by naming its parent", () => {
    expect(keys(findTodos(family, "yuto dentist", []))).toEqual(["t3"]);
  });

  it("finds todos under collapsed parents and completed todos, so the dialog reaches what the outline hides", () => {
    expect(keys(findTodos(family, "bike", []))).toEqual(["t5"]);
  });

  it("needs every word, in any case, so each word added narrows the list", () => {
    expect(keys(findTodos(family, "DENTIST", []))).toEqual(["t3", "t7"]);
    expect(keys(findTodos(family, "dentist  home", []))).toEqual(["t7"]);
  });

  it("gives the todos above each result from the top, so the path line can name them", () => {
    expect(findTodos(family, "winter", [])).toEqual([{ key: "t4", ancestors: ["t1", "t2"] }]);
  });

  it("finds nothing for a blank query, so the dialog shows recent work instead", () => {
    expect(findTodos(family, "  ", [])).toEqual([]);
  });

  it("puts open todos first, then todos naming more of the words themselves, then the ones worked on last, then outline order, so the likeliest todo is on top", () => {
    const outline = fromTodos([
      todo(1, "Plan trip"),
      todo(2, "Trip hotel receipts", 1, { done: true }),
      todo(3, "Hotel", 1),
      todo(4, "Hotel options", 1),
      todo(5, "Book trip hotel", 1),
    ]);

    expect(keys(findTodos(outline, "trip hotel", []))).toEqual(["t5", "t3", "t4", "t2"]);
    expect(keys(findTodos(outline, "trip hotel", ["t2", "t4"]))).toEqual(["t5", "t4", "t3", "t2"]);
  });
});

describe("marked", () => {
  it("marks every occurrence of every word whatever its case, so the member sees why a todo matched", () => {
    expect(marked("Dentist, then DENTIST again", ["dentist", "again"])).toEqual([
      { text: "Dentist", match: true },
      { text: ", then ", match: false },
      { text: "DENTIST", match: true },
      { text: " ", match: false },
      { text: "again", match: true },
    ]);
  });

  it("marks the right letters after one that grows when lowercased, such as the Turkish İ", () => {
    expect(marked("İİx", ["x"])).toEqual([
      { text: "İİ", match: false },
      { text: "x", match: true },
    ]);
  });
});

describe("recent work", () => {
  const now = new Date("2026-12-10T03:00:00Z");
  const at = (time: string) => new Date(time);

  it("files work under the member's own calendar day, so something done after midnight there is today", () => {
    expect(whenOf(at("2026-12-09T15:30:00Z"), now, "Asia/Tokyo")).toBe("Today");
    expect(whenOf(at("2026-12-09T14:30:00Z"), now, "Asia/Tokyo")).toBe("Yesterday");
  });

  it("calls the five days before yesterday this week and anything older earlier", () => {
    expect(whenOf(at("2026-12-07T23:00:00Z"), now, "Asia/Tokyo")).toBe("This week");
    expect(whenOf(at("2026-12-04T01:00:00Z"), now, "Asia/Tokyo")).toBe("This week");
    expect(whenOf(at("2026-12-03T14:00:00Z"), now, "Asia/Tokyo")).toBe("Earlier");
  });

  it("counts calendar days rather than 24-hour spans, so the day after a clock change still has a yesterday", () => {
    expect(whenOf(at("2026-03-08T16:00:00Z"), at("2026-03-09T04:30:00Z"), "America/New_York")).toBe(
      "Yesterday",
    );
  });

  const items: Recent[] = [
    { id: 3, kind: "commented", at: "2026-12-10T02:00:00Z", via: "app" },
    { id: 9, kind: "created", at: "2026-12-10T01:30:00Z", via: null },
    { id: 8, kind: "created", at: "2026-12-10T01:00:00Z", via: null },
    { id: 4, kind: "created", at: "2026-12-10T00:00:00Z", via: null },
    { id: 7, kind: "created", at: "2026-12-09T03:00:00Z", via: null },
    { id: 5, kind: "completed", at: "2026-12-08T03:00:00Z", via: null },
    { id: 1, kind: "renamed", at: "2026-12-01T03:00:00.123Z", via: null },
  ];
  const keyOf = (id: number) => (id === 9 ? null : `t${id}`);
  const grouped = (onlyOpen: boolean) =>
    recentGroups(items, keyOf, family, onlyOpen, now, "Asia/Tokyo").map((group) => [
      group.label,
      group.rows.map((row) => row.key),
    ]);

  it("groups recent work by day in the server's order and skips todos not in the outline, so a todo deleted elsewhere is never offered", () => {
    expect(grouped(false)).toEqual([
      ["Today", ["t3", "t4"]],
      ["Yesterday", ["t7"]],
      ["This week", ["t5"]],
      ["Earlier", ["t1"]],
    ]);
  });

  it("hides completed todos when only open ones are asked for, leaving out a day with nothing left", () => {
    expect(grouped(true)).toEqual([
      ["Today", ["t3", "t4"]],
      ["Yesterday", ["t7"]],
      ["Earlier", ["t1"]],
    ]);
  });

  const item = (kind: Recent["kind"], time: string, via: Recent["via"] = null): Recent => ({
    id: 1,
    kind,
    at: time,
    via,
  });
  const phrases = (withDay: boolean) =>
    [
      item("commented", "2026-12-10T05:32:10.120Z", "app"),
      item("created", "2026-12-09T03:30:00Z"),
      item("renamed", "2026-12-08T03:00:00Z"),
      item("completed", "2026-12-03T03:00:00Z"),
      item("reopened", "2025-12-31T03:00:00Z"),
    ].map((one) => phraseOf(one, now, withDay, "Asia/Tokyo"));

  it("says what happened and when, leaving the day to the group heading: a time today and yesterday, the weekday this week, the date before that", () => {
    expect(phrases(false)).toEqual([
      "commented at 14:32",
      "added at 12:30",
      "renamed on Tuesday",
      "completed on Dec 3",
      "reopened on Dec 31, 2025",
    ]);
  });

  it("names the day for search results, where no group heading says it", () => {
    expect(phrases(true)).toEqual([
      "commented today at 14:32",
      "added yesterday at 12:30",
      "renamed on Tuesday",
      "completed on Dec 3",
      "reopened on Dec 31, 2025",
    ]);
  });

  it("credits Claude for comments written through MCP, so they are told apart from the member's own", () => {
    const today = "2026-12-10T05:32:00Z";
    expect(
      [
        item("commented", today, "mcp"),
        item("comment_edited", today, "mcp"),
        item("comment_edited", today, "app"),
      ].map((one) => phraseOf(one, now, false, "Asia/Tokyo")),
    ).toEqual([
      "Claude commented at 14:32",
      "Claude edited a comment at 14:32",
      "edited a comment at 14:32",
    ]);
  });
});

describe("excerpt", () => {
  it("cuts a long comment to about 50 characters from about 15 before the match, marking each cut with …", () => {
    expect(
      excerpt(
        "Looked up the model number of the fan. The XX-123 filter fits, so I ordered two of them from the shop today.",
        "xx-123",
      ),
    ).toBe("…f the fan. The XX-123 filter fits, so I ordered tw…");
  });

  it("shows a short comment whole on one line, finding the match whatever its case", () => {
    expect(excerpt("Second line\nmentions the Filter", "filter")).toBe(
      "Second line mentions the Filter",
    );
  });

  it("fills the excerpt from before the match when the match is near the end, so it still shows about 50 characters", () => {
    const comment = `${"a".repeat(80)} the end`;
    expect(excerpt(comment, "end")).toBe(`…${"a".repeat(42)} the end`);
  });

  it("never cuts an emoji in half", () => {
    expect(excerpt(`${"😀".repeat(40)}match`, "match")).toBe(`…${"😀".repeat(23)}match`);
  });
});

describe("revealing a todo", () => {
  const nested = fromTodos([
    todo(1, "Home", null, { collapsed: true }),
    todo(2, "Cleaning", 1),
    todo(3, "Kitchen", 2, { collapsed: true }),
    todo(4, "Fan filter", 3, { collapsed: true }),
    todo(5, "Order it", 4),
  ]);

  it("expands every collapsed todo above the target with the update an expand sends, in one change, so it syncs and undoes like the member's own expand", () => {
    const change = expandTo(nested, "t4")!;

    expect(change.ops).toEqual([
      ...setCollapsed(nested, "t1", false)!.ops,
      ...setCollapsed(nested, "t3", false)!.ops,
    ]);
    expect(visibleRows(change.outline, true).map((row) => row.key)).toEqual([
      "t1",
      "t2",
      "t3",
      "t4",
    ]);
    expect(sameOutline(applyOps(change.outline, undoFor(nested, change.ops)), nested)).toBe(true);
  });

  it("changes nothing when no todo above the target is collapsed, so the jump adds no undo step or request", () => {
    expect(expandTo(nested, "t1")).toBeNull();
    expect(expandTo(family, "t7")).toBeNull();
  });

  it("asks for completed todos to be shown when the target or a todo above it is completed, since it would stay hidden otherwise", () => {
    const outline = fromTodos([
      todo(1, "Trip", null, { done: true }),
      todo(2, "Tickets", 1, { done: true }),
      todo(3, "Home"),
      todo(4, "Bulb", 3, { done: true }),
      todo(5, "Rent", 3),
    ]);

    expect(["t2", "t4", "t5"].map((key) => hiddenAsDone(outline, key))).toEqual([
      true,
      true,
      false,
    ]);
  });

  it("says the comments could not be searched instead of No matches, so being offline does not read as the todo not existing", () => {
    const loaded = { loaded: true, failed: false };

    expect(statusOf("dentist", 0, loaded, { hits: null })).toBe("Couldn't search comments.");
    expect(statusOf("dentist", 2, loaded, { hits: null })).toBe("Couldn't search comments.");
    expect(statusOf("dentist", 0, loaded, { hits: [] })).toBe("No matches.");
    expect(statusOf("dentist", 1, loaded, { hits: [] })).toBeNull();
  });

  it("waits for the comment search before saying No matches, so a todo found only by its comments is not ruled out early", () => {
    expect(statusOf("dentist", 0, { loaded: true, failed: false }, null)).toBeNull();
  });

  it("says recent work could not be loaded only when there is no earlier list to show", () => {
    expect(statusOf("", 0, { loaded: false, failed: true }, null)).toBe(
      "Couldn't load recent work.",
    );
    expect(statusOf("", 3, { loaded: true, failed: true }, null)).toBeNull();
    expect(statusOf("", 0, { loaded: false, failed: false }, null)).toBeNull();
  });
});
