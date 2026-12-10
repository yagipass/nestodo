import { describe, expect, it } from "vite-plus/test";
import { setEventTimeDirectly, setTimeDirectly, signedInUser } from "./helpers";

describe("recent activity", () => {
  it("lists each todo once, at the last thing done to it, newest first, so the todo worked on last is at the top", async () => {
    const client = await signedInUser();
    const commented = await client.createTodo("commented");
    const completed = await client.createTodo("completed");
    const added = await client.createTodo("added");
    const comment = await client.comment(commented.id, "asked for a quote");
    await client.patch(completed.id, { completed: true });
    setTimeDirectly("todos", "created_at", commented.id, "2026-12-01 09:00:00");
    setTimeDirectly("todos", "created_at", completed.id, "2026-12-02 09:00:00");
    setTimeDirectly("todos", "created_at", added.id, "2026-12-03 09:00:00");
    setTimeDirectly("todo_comments", "created_at", comment.id, "2026-12-04 09:00:00.000");
    setEventTimeDirectly(completed.id, "completed", "2026-12-05 09:00:00");

    expect(await client.recent()).toEqual([
      { id: completed.id, kind: "completed", at: "2026-12-05T09:00:00Z", via: null },
      { id: commented.id, kind: "commented", at: "2026-12-04T09:00:00.000Z", via: "app" },
      { id: added.id, kind: "created", at: "2026-12-03T09:00:00Z", via: null },
    ]);
  });

  it("shows a reopened todo and an edited comment as what was done last, so going back to a todo moves it up", async () => {
    const client = await signedInUser();
    const reopened = await client.createTodo("reopened");
    const edited = await client.createTodo("edited");
    const comment = await client.comment(edited.id, "first draft");
    await client.patch(reopened.id, { completed: true });
    await client.patch(reopened.id, { completed: false });
    expect((await client.editComment(comment.id, "second draft")).status).toBe(200);
    setEventTimeDirectly(reopened.id, "completed", "2026-12-01 09:00:00");
    setEventTimeDirectly(reopened.id, "reopened", "2026-12-01 10:00:00");
    setTimeDirectly("todo_comments", "created_at", comment.id, "2026-12-01 09:00:00.000");
    setTimeDirectly("todo_comments", "edited_at", comment.id, "2026-12-01 11:00:00.000");
    for (const todo of [reopened, edited])
      setTimeDirectly("todos", "created_at", todo.id, "2026-11-30 09:00:00");

    expect(await client.recent()).toEqual([
      { id: edited.id, kind: "comment_edited", at: "2026-12-01T11:00:00.000Z", via: "app" },
      { id: reopened.id, kind: "reopened", at: "2026-12-01T10:00:00Z", via: null },
    ]);
  });

  it("takes the later of two things done in the same second, so completing and then undoing it does not leave the todo listed as completed", async () => {
    const client = await signedInUser();
    const undone = await client.createTodo("undone");
    const redone = await client.createTodo("redone");
    await client.patch(undone.id, { completed: true });
    await client.patch(undone.id, { completed: false });
    await client.patch(redone.id, { completed: true });
    await client.patch(redone.id, { completed: false });
    await client.patch(redone.id, { completed: true });
    for (const todo of [undone, redone]) {
      setTimeDirectly("todos", "created_at", todo.id, "2026-11-30 09:00:00");
      setEventTimeDirectly(todo.id, "completed", "2026-12-01 09:00:00");
      setEventTimeDirectly(todo.id, "reopened", "2026-12-01 09:00:00");
    }

    expect((await client.recent()).map(({ id, kind }) => ({ id, kind }))).toEqual([
      { id: redone.id, kind: "completed" },
      { id: undone.id, kind: "reopened" },
    ]);
  });

  it("counts a todo as renamed only when its title really changes after its first minutes, so typing a new todo's title still reads as adding it", async () => {
    const client = await signedInUser();
    const fresh = await client.createTodo("");
    await client.patch(fresh.id, { title: "buy milk" });
    const old = await client.createTodo("dentist");
    setTimeDirectly("todos", "created_at", old.id, "2026-11-01 09:00:00");
    await client.patch(old.id, { title: "dentist", collapsed: true });

    expect((await client.recent()).map(({ id, kind }) => ({ id, kind }))).toEqual([
      { id: fresh.id, kind: "created" },
      { id: old.id, kind: "created" },
    ]);

    await client.patch(old.id, { title: "dentist on Friday" });

    const [first] = await client.recent();
    expect(first).toMatchObject({ id: old.id, kind: "renamed", via: null });
    expect(Date.parse(first.at)).toBeGreaterThan(Date.parse("2026-11-01T09:10:00Z"));
  });

  it("keeps when a todo was renamed through deleting and restoring it, so undoing a delete does not lose its place", async () => {
    const client = await signedInUser();
    const todo = await client.createTodo("plan");
    setTimeDirectly("todos", "created_at", todo.id, "2026-11-01 09:00:00");
    setTimeDirectly("todos", "title_edited_at", todo.id, "2026-12-01 09:00:00");

    expect((await client.request(`/api/v1/todos/${todo.id}`, { method: "DELETE" })).status).toBe(
      204,
    );
    expect((await client.restore(todo.id)).status).toBe(200);

    expect(await client.recent()).toEqual([
      { id: todo.id, kind: "renamed", at: "2026-12-01T09:00:00Z", via: null },
    ]);
  });

  it("leaves out deleted todos and other members' todos, and lists no more than asked", async () => {
    const client = await signedInUser();
    const other = await signedInUser();
    const kept = await client.createTodo("kept");
    const latest = await client.createTodo("latest");
    const gone = await client.createTodo("gone", { comment: "about to go" });
    await other.createTodo("theirs");
    expect((await client.request(`/api/v1/todos/${gone.id}`, { method: "DELETE" })).status).toBe(
      204,
    );
    setTimeDirectly("todos", "created_at", kept.id, "2026-12-01 09:00:00");
    setTimeDirectly("todos", "created_at", latest.id, "2026-12-02 09:00:00");

    expect((await client.recent()).map((item) => item.id)).toEqual([latest.id, kept.id]);
    expect((await client.recent(1)).map((item) => item.id)).toEqual([latest.id]);
  });

  it("refuses a limit outside 1 to 200", async () => {
    const client = await signedInUser();

    for (const limit of ["0", "201", "two"])
      expect((await client.request(`/api/v1/recent?limit=${limit}`)).status).toBe(400);
  });
});
