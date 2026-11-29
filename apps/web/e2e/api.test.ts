import { describe, expect, it } from "vite-plus/test";
import { json, Session, signedInUser, type Todo } from "./helpers";

async function shape(client: Session) {
  return (await client.todos()).map(({ title, parentId, position }) => ({
    title,
    parentId,
    position,
  }));
}

describe("todo API for the web, CLI and Android apps", () => {
  it("rejects requests without credentials", async () => {
    const res = await new Session().request("/api/v1/todos");
    expect(res.status).toBe(401);
  });

  it("lets a signed-in client create, read, update and delete its todos", async () => {
    const client = await signedInUser();
    const created = await client.createTodo("write report");
    expect(created).toMatchObject({
      title: "write report",
      parentId: null,
      position: 0,
      completedAt: null,
      collapsed: false,
    });

    expect(await client.todos()).toEqual([created]);

    const patched = await client.patch(created.id, {
      completed: true,
      title: "report sent",
      collapsed: true,
    });
    expect(patched.status).toBe(200);
    const { todo } = await json<{ todo: Todo }>(patched);
    expect(todo).toMatchObject({ id: created.id, title: "report sent", collapsed: true });
    expect(todo.completedAt).not.toBeNull();

    expect((await client.request(`/api/v1/todos/${created.id}`, { method: "DELETE" })).status).toBe(
      204,
    );
    expect((await client.request(`/api/v1/todos/${created.id}`)).status).toBe(404);
  });

  it("keeps an empty todo so an outline row can exist before anything is typed into it", async () => {
    const client = await signedInUser();
    expect((await client.createTodo("")).title).toBe("");
  });

  it("stores a title without trimming it, so a space typed before switching away is still there on return", async () => {
    const client = await signedInUser();
    expect((await client.createTodo("Call ")).title).toBe("Call ");
  });

  it("turns line breaks in a title into spaces, so a title pasted from several lines stays one line that every client edits the same way", async () => {
    const client = await signedInUser();
    const created = await client.createTodo("buy\nmilk\r\nand eggs\r");
    expect(created.title).toBe("buy milk and eggs ");

    const patched = await client.patch(created.id, { title: "call\rthe dentist" });
    expect((await json<{ todo: Todo }>(patched)).todo.title).toBe("call the dentist");
  });

  it("starts a todo's work log with the comment given while adding it, so a link shared from another app arrives in one request", async () => {
    const client = await signedInUser();
    const created = await client.createTodo("book hotel", {
      comment: "near the station\nhttps://example.com/hotel/4821",
    });

    expect(created.commentCount).toBe(1);
    expect(
      (await client.timeline(created.id)).map((item) =>
        item.type === "comment" ? item.body : item.kind,
      ),
    ).toEqual(["created", "near the station\nhttps://example.com/hotel/4821"]);
  });

  it("counts the comments on each todo in the list, so a row can show the size of its log without loading it", async () => {
    const client = await signedInUser();
    const hotel = await client.createTodo("book hotel");
    const milk = await client.createTodo("buy milk");
    expect(hotel.commentCount).toBe(0);

    await client.comment(hotel.id, "asked two hotels");
    const second = await client.comment(hotel.id, "the first one is full");
    await client.deleteComment(second.id);

    expect((await client.todos()).map(({ id, commentCount }) => ({ id, commentCount }))).toEqual([
      { id: hotel.id, commentCount: 1 },
      { id: milk.id, commentCount: 0 },
    ]);
  });

  it("refuses an empty first comment instead of starting the log with nothing, leaving the outline unchanged", async () => {
    const client = await signedInUser();
    const res = await client.request("/api/v1/todos", {
      method: "POST",
      body: { title: "book hotel", comment: " \n " },
    });

    expect(res.status).toBe(400);
    expect(JSON.stringify(await res.json())).toContain("Comment must not be empty");
    expect(await client.todos()).toEqual([]);
  });

  it("rejects a title over 2000 characters with the validation message", async () => {
    const client = await signedInUser();
    const res = await client.request("/api/v1/todos", {
      method: "POST",
      body: { title: "x".repeat(2001) },
    });
    expect(res.status).toBe(400);
    expect(JSON.stringify(await res.json())).toContain("Title must be 2000 characters or fewer");
    expect(await client.todos()).toEqual([]);
  });

  it("measures a title after its line breaks become spaces, so a pasted title that fits once it is one line is not refused", async () => {
    const client = await signedInUser();
    const created = await client.createTodo(`${"x".repeat(1998)}\r\ny`);
    expect(created.title).toBe(`${"x".repeat(1998)} y`);
  });

  it("counts a title in UTF-16 units like the web and Android editors, so a title of emoji saved from the CLI or Claude is never too long to edit there", async () => {
    const client = await signedInUser();
    const longest = "😀".repeat(1000);
    expect((await client.createTodo(longest)).title).toBe(longest);

    const res = await client.request("/api/v1/todos", {
      method: "POST",
      body: { title: "😀".repeat(1001) },
    });

    expect(res.status).toBe(400);
    expect(JSON.stringify(await res.json())).toContain("Title must be 2000 characters or fewer");
    expect((await client.todos()).map((todo) => todo.title)).toEqual([longest]);
  });

  it("inserts a todo at the requested index so a new row can appear in the middle of a list", async () => {
    const client = await signedInUser();
    await client.createTodo("first");
    await client.createTodo("last");
    await client.createTodo("middle", { index: 1 });

    expect(await shape(client)).toEqual([
      { title: "first", parentId: null, position: 0 },
      { title: "middle", parentId: null, position: 1 },
      { title: "last", parentId: null, position: 2 },
    ]);
  });

  it("lists every todo right after its parent so clients can draw the outline without sorting", async () => {
    const client = await signedInUser();
    const work = await client.createTodo("work");
    await client.createTodo("home");
    const release = await client.createTodo("release", { parentId: work.id });
    await client.createTodo("notes", { parentId: release.id });
    await client.createTodo("expenses", { parentId: work.id });

    expect((await client.todos()).map((t) => t.title)).toEqual([
      "work",
      "release",
      "notes",
      "expenses",
      "home",
    ]);
  });

  it("moves a todo under another parent, closing the gap it left and opening one where it lands", async () => {
    const client = await signedInUser();
    const a = await client.createTodo("a");
    const b = await client.createTodo("b");
    await client.createTodo("c");
    const b1 = await client.createTodo("b1", { parentId: b.id });

    expect((await client.patch(a.id, { parentId: b.id, index: 0 })).status).toBe(200);

    expect(await shape(client)).toEqual([
      { title: "b", parentId: null, position: 0 },
      { title: "a", parentId: b.id, position: 0 },
      { title: "b1", parentId: b.id, position: 1 },
      { title: "c", parentId: null, position: 1 },
    ]);

    const outdented = await json<{ todo: Todo }>(
      await client.patch(b1.id, { parentId: null, index: 1 }),
    );
    expect(outdented.todo).toMatchObject({ parentId: null, position: 1 });
    expect((await client.todos()).map((t) => t.title)).toEqual(["b", "a", "b1", "c"]);
  });

  it("puts a todo last under its new parent when the move gives no index, as Claude's update_todo tool tells it", async () => {
    const client = await signedInUser();
    const a = await client.createTodo("a");
    const b = await client.createTodo("b");
    await client.createTodo("b1", { parentId: b.id });
    await client.createTodo("b2", { parentId: b.id });

    expect((await client.patch(a.id, { parentId: b.id })).status).toBe(200);

    expect(await shape(client)).toEqual([
      { title: "b", parentId: null, position: 0 },
      { title: "b1", parentId: b.id, position: 0 },
      { title: "b2", parentId: b.id, position: 1 },
      { title: "a", parentId: b.id, position: 2 },
    ]);
  });

  it("reorders a todo among its siblings when only an index is given", async () => {
    const client = await signedInUser();
    const a = await client.createTodo("a");
    await client.createTodo("b");
    await client.createTodo("c");

    await client.patch(a.id, { index: 2 });
    expect((await client.todos()).map((t) => t.title)).toEqual(["b", "c", "a"]);
  });

  it("leaves a todo in place when a change names its current parent without an index, so a client echoing parentId back does not send it last", async () => {
    const client = await signedInUser();
    const a = await client.createTodo("a");
    const b = await client.createTodo("b");
    await client.createTodo("c");
    const b1 = await client.createTodo("b1", { parentId: b.id });
    await client.createTodo("b2", { parentId: b.id });

    expect((await client.patch(a.id, { parentId: null, completed: true })).status).toBe(200);
    expect((await client.patch(b1.id, { parentId: b.id, title: "b1 renamed" })).status).toBe(200);

    expect((await client.todos()).map((t) => t.title)).toEqual(["a", "b", "b1 renamed", "b2", "c"]);
  });

  it("moves a todo among its siblings when a change names its current parent with a new index, which is what every client sends to move a row up or down", async () => {
    const client = await signedInUser();
    const a = await client.createTodo("a");
    await client.createTodo("b");
    await client.createTodo("c");

    expect((await client.patch(a.id, { parentId: null, index: 2 })).status).toBe(200);

    expect((await client.todos()).map((t) => t.title)).toEqual(["b", "c", "a"]);
  });

  it("refuses to move a todo under itself or its own descendant, which would cut the subtree out of the outline", async () => {
    const client = await signedInUser();
    const parent = await client.createTodo("parent");
    const child = await client.createTodo("child", { parentId: parent.id });

    for (const target of [parent.id, child.id]) {
      const res = await client.patch(parent.id, { parentId: target });
      expect(res.status).toBe(400);
      expect(await json<{ message: string }>(res)).toMatchObject({
        message: "A todo cannot be moved under itself",
      });
    }
    expect(await shape(client)).toEqual([
      { title: "parent", parentId: null, position: 0 },
      { title: "child", parentId: parent.id, position: 0 },
    ]);
  });

  it("keeps every todo within 64 levels, so a member's outline can always be listed and archived", async () => {
    const client = await signedInUser();
    const levels = [await client.createTodo("level 1")];
    while (levels.length < 64)
      levels.push(
        await client.createTodo(`level ${levels.length + 1}`, { parentId: levels.at(-1)!.id }),
      );
    const branch = await client.createTodo("branch");
    await client.createTodo("leaf", { parentId: branch.id });

    const tooDeep = [
      await client.request("/api/v1/todos", {
        method: "POST",
        body: { title: "level 65", parentId: levels[63].id },
      }),
      await client.patch(branch.id, { parentId: levels[62].id }),
    ];
    for (const res of tooDeep) {
      expect(res.status).toBe(400);
      expect(await json<{ message: string }>(res)).toMatchObject({
        message: "Todos cannot be nested more than 64 levels deep",
      });
    }
    expect((await client.todos()).find((t) => t.title === "branch")!.parentId).toBeNull();

    expect((await client.patch(branch.id, { parentId: levels[61].id })).status).toBe(200);
    const titles = (await client.todos()).map((t) => t.title);
    expect(titles).toHaveLength(66);
    expect(titles.slice(-5)).toEqual(["level 62", "level 63", "level 64", "branch", "leaf"]);
  });

  it("refuses another user's todo as a parent without revealing it", async () => {
    const owner = await signedInUser();
    const other = await signedInUser();
    const secret = await owner.createTodo("secret");

    const res = await other.request("/api/v1/todos", {
      method: "POST",
      body: { title: "sneaky", parentId: secret.id },
    });
    expect(res.status).toBe(400);
    expect(await json<{ message: string }>(res)).toMatchObject({
      message: "Parent todo not found",
    });
    expect(await owner.todos()).toEqual([secret]);
  });

  it("keeps an icon apart from the title and removes it with null, so every client draws the same emoji without cutting it out of the title", async () => {
    const client = await signedInUser();
    const created = await client.createTodo("groceries", { icon: "🛒" });
    expect(created).toMatchObject({ title: "groceries", icon: "🛒" });

    const changed = await json<{ todo: Todo }>(await client.patch(created.id, { icon: "🗑️" }));
    expect(changed.todo).toMatchObject({ title: "groceries", icon: "🗑️" });

    const removed = await json<{ todo: Todo }>(await client.patch(created.id, { icon: null }));
    expect(removed.todo).toMatchObject({ title: "groceries", icon: null });
    expect((await client.todos())[0].icon).toBeNull();
  });

  it("leaves the icon alone when a change does not name it, so renaming or completing a todo from an app that predates icons keeps it", async () => {
    const client = await signedInUser();
    const created = await client.createTodo("dentist", { icon: "🦷" });

    await client.patch(created.id, { title: "dentist at 3pm", completed: true, collapsed: true });

    expect((await client.todos())[0]).toMatchObject({ title: "dentist at 3pm", icon: "🦷" });
  });

  it("refuses an icon that is not one emoji, leaving the todo as it was, so no app is handed a value it cannot draw in the icon slot", async () => {
    const client = await signedInUser();
    const created = await client.createTodo("letters", { icon: "📮" });

    for (const icon of ["📮📮", "a", "line:cart:green", ""]) {
      const res = await client.patch(created.id, { icon });
      expect(res.status, icon).toBe(400);
      expect(JSON.stringify(await res.json())).toContain("Icon must be one emoji");
    }
    const refused = await client.request("/api/v1/todos", {
      method: "POST",
      body: { title: "x", icon: "★" },
    });
    expect(refused.status).toBe(400);

    expect(await client.todos()).toEqual([created]);
  });

  it("brings icons back with an undone delete, so undo restores the rows exactly as they looked", async () => {
    const client = await signedInUser();
    const trip = await client.createTodo("trip", { icon: "✈️" });
    await client.createTodo("hotel", { parentId: trip.id, icon: "🏛️" });
    await client.createTodo("tickets", { parentId: trip.id });
    const before = await client.todos();

    await client.request(`/api/v1/todos/${trip.id}?recursive=true`, { method: "DELETE" });
    expect((await client.restore(trip.id)).status).toBe(200);

    expect(await client.todos()).toEqual(before);
    expect(before.map((todo) => todo.icon)).toEqual(["✈️", "🏛️", null]);
  });

  it("deletes a todo together with everything under it and closes the gap among its siblings", async () => {
    const client = await signedInUser();
    const doomed = await client.createTodo("doomed");
    await client.createTodo("kept");
    const child = await client.createTodo("child", { parentId: doomed.id });
    const grandchild = await client.createTodo("grandchild", { parentId: child.id });

    expect(
      (await client.request(`/api/v1/todos/${doomed.id}?recursive=true`, { method: "DELETE" }))
        .status,
    ).toBe(204);

    expect(await shape(client)).toEqual([{ title: "kept", parentId: null, position: 0 }]);
    for (const gone of [child, grandchild]) {
      expect((await client.request(`/api/v1/todos/${gone.id}`)).status).toBe(404);
    }
  });

  it("completes every open todo under a todo along with it, keeping when the others were completed, so a completed todo never hides an open one", async () => {
    const client = await signedInUser();
    const trip = await client.createTodo("trip");
    const tickets = await client.createTodo("tickets", { parentId: trip.id });
    const hotel = await client.createTodo("hotel", { parentId: trip.id });
    await client.createTodo("check in online", { parentId: hotel.id });
    const { todo: booked } = await json<{ todo: Todo }>(
      await client.patch(tickets.id, { completed: true }),
    );

    expect((await client.patch(trip.id, { completed: true })).status).toBe(200);

    const todos = await client.todos();
    expect(todos.every((todo) => todo.completedAt !== null)).toBe(true);
    expect(todos.find((todo) => todo.id === tickets.id)!.completedAt).toBe(booked.completedAt);
  });

  it("reopens only the todo itself when it is reopened, leaving the todos under it completed", async () => {
    const client = await signedInUser();
    const trip = await client.createTodo("trip");
    await client.createTodo("tickets", { parentId: trip.id });
    await client.patch(trip.id, { completed: true });

    await client.patch(trip.id, { completed: false });

    expect(
      (await client.todos()).map(({ title, completedAt }) => [title, completedAt !== null]),
    ).toEqual([
      ["trip", false],
      ["tickets", true],
    ]);
  });

  it("reopens every completed todo above a todo that is reopened, added or moved in with open todos, so it never ends up hidden under a completed one", async () => {
    const client = await signedInUser();
    const trip = await client.createTodo("trip");
    const hotel = await client.createTodo("hotel", { parentId: trip.id });
    const checkIn = await client.createTodo("check in online", { parentId: hotel.id });
    const unpack = await client.createTodo("unpack");
    const done = async () =>
      (await client.todos()).filter((todo) => todo.completedAt !== null).map((todo) => todo.title);

    await client.patch(trip.id, { completed: true });
    await client.patch(checkIn.id, { completed: false });
    expect(await done()).toEqual([]);

    await client.patch(trip.id, { completed: true });
    await client.createTodo("print the map", { parentId: hotel.id });
    expect(await done()).toEqual(["check in online"]);

    await client.request(`/api/v1/todos/${trip.id}?recursive=true`, { method: "DELETE" });
    const home = await client.createTodo("home");
    await client.patch(home.id, { completed: true });
    await client.patch(unpack.id, { parentId: home.id });
    expect(await done()).toEqual([]);
  });

  it("keeps a completed todo completed when a completed todo is moved under it, since nothing open ends up there", async () => {
    const client = await signedInUser();
    const trip = await client.createTodo("trip");
    const unpack = await client.createTodo("unpack");
    await client.patch(trip.id, { completed: true });
    await client.patch(unpack.id, { completed: true });

    await client.patch(unpack.id, { parentId: trip.id });

    expect(
      (await client.todos()).map(({ title, completedAt }) => [title, completedAt !== null]),
    ).toEqual([
      ["trip", true],
      ["unpack", true],
    ]);
  });

  it("refuses to delete a todo with todos under it unless asked to, so a client that never saw them cannot remove them", async () => {
    const client = await signedInUser();
    const parent = await client.createTodo("parent");
    await client.createTodo("added on another device", { parentId: parent.id });

    const res = await client.request(`/api/v1/todos/${parent.id}`, { method: "DELETE" });

    expect(res.status).toBe(409);
    expect(await json<{ error: string }>(res)).toMatchObject({ error: "has_children" });
    expect(await shape(client)).toEqual([
      { title: "parent", parentId: null, position: 0 },
      { title: "added on another device", parentId: parent.id, position: 0 },
    ]);
  });

  it.each([
    { method: "GET", body: undefined },
    { method: "PATCH", body: { title: "hijacked" } },
    { method: "DELETE", body: undefined },
  ])(
    "answers $method on another user's todo with 404 and leaves it untouched",
    async ({ method, body }) => {
      const owner = await signedInUser();
      const other = await signedInUser();
      const todo = await owner.createTodo("private");

      expect((await other.request(`/api/v1/todos/${todo.id}`, { method, body })).status).toBe(404);
      const ownerView = await owner.request(`/api/v1/todos/${todo.id}`);
      expect((await json<{ todo: Todo }>(ownerView)).todo).toEqual(todo);

      expect((await owner.request(`/api/v1/todos/${todo.id}`, { method, body })).status).not.toBe(
        404,
      );
    },
  );
});
