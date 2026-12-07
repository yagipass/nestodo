import { beforeEach, describe, expect, inject, it } from "vite-plus/test";
import {
  ageLinkPreviewDirectly,
  json,
  png,
  runCron,
  signedInUser,
  storedObjectKeys,
  type Session,
} from "./helpers";

const DAILY = "0 18 * * *";
const linkSite = inject("linkSite");
const baseUrl = inject("baseUrl");

type LinkPreview = { url: string; title: string | null; image: string | null };

type SiteRequest = { path: string; headers: Record<string, string | undefined> };

async function servePage(
  path: string,
  body: string | Uint8Array,
  { status = 200, contentType = "text/html; charset=utf-8" } = {},
) {
  const res = await fetch(`${linkSite.url}/__pages`, {
    method: "PUT",
    body: JSON.stringify({
      path,
      status,
      headers: { "Content-Type": contentType },
      body: Buffer.from(body).toString("base64"),
    }),
  });
  expect(res.status).toBe(204);
}

async function siteRequests() {
  return json<SiteRequest[]>(await fetch(`${linkSite.url}/__requests`));
}

function article(title: string, image = "/cover.png") {
  return `<!doctype html><html><head><meta property="og:title" content="${title}"><meta property="og:image" content="${image}"></head><body></body></html>`;
}

async function previewOf(member: Session, commentId: number) {
  const res = await member.request(`/api/v1/comments/${commentId}/link-preview`);
  expect(res.status).toBe(200);
  return (await json<{ preview: LinkPreview | null }>(res)).preview;
}

function imageIdOf(preview: LinkPreview | null) {
  const id = preview?.image?.split("/").at(-1) ?? "";
  expect(id).toMatch(/^[0-9a-f-]{36}$/);
  return id;
}

function stored(imageId: string) {
  return storedObjectKeys(`link-previews/${imageId}`).length > 0;
}

beforeEach(async () => {
  await fetch(`${linkSite.url}/__requests`, { method: "DELETE" });
});

describe("a preview of the first link in a comment", () => {
  it("shows the page's title and picture, and serves the picture from Nestodo with the type its bytes prove, so the site cannot make it run as a page", async () => {
    const cover = png([30, 120, 200]);
    await servePage("/rain", article("Rain all week"));
    await servePage("/cover.png", cover, { contentType: "text/html" });
    const member = await signedInUser();
    const todo = await member.createTodo("read later");
    const comment = await member.comment(
      todo.id,
      `read ${linkSite.url}/rain and then ${linkSite.url}/second`,
    );

    const preview = await previewOf(member, comment.id);

    expect(preview).toEqual({
      url: `${linkSite.url}/rain`,
      title: "Rain all week",
      image: expect.stringMatching(/^\/api\/v1\/link-preview-images\/[0-9a-f-]{36}$/),
    });
    const served = await member.request(preview!.image!);
    expect(served.status).toBe(200);
    expect(served.headers.get("content-type")).toBe("image/png");
    expect(served.headers.get("x-content-type-options")).toBe("nosniff");
    expect(served.headers.get("content-disposition")).toBe("attachment");
    expect(served.headers.get("cache-control")).toBe("private, max-age=31536000, immutable");
    expect(Buffer.from(await served.arrayBuffer())).toEqual(cover);
    expect((await siteRequests()).map((request) => request.path)).toEqual(["/rain", "/cover.png"]);
  });

  it("sends the site nothing that identifies the member or Nestodo, so a page cannot learn who reads it or where Nestodo lives", async () => {
    await servePage("/quiet", article("Quiet"));
    await servePage("/cover.png", png([0, 0, 0]), { contentType: "image/png" });
    const member = await signedInUser();
    const todo = await member.createTodo("read later");
    const comment = await member.comment(todo.id, `${linkSite.url}/quiet`);

    await previewOf(member, comment.id);

    const requests = await siteRequests();
    expect(requests).toHaveLength(2);
    for (const { headers } of requests) {
      expect(headers.cookie).toBeUndefined();
      expect(headers.authorization).toBeUndefined();
      expect(headers["cf-access-jwt-assertion"]).toBeUndefined();
      expect(headers.referer).toBeUndefined();
      expect(headers.origin).toBeUndefined();
      expect(JSON.stringify(headers)).not.toContain(new URL(baseUrl).host);
      expect(JSON.stringify(headers)).not.toContain("@e2e.test");
    }
  });

  it("asks the site once and answers from storage after that, so opening a thread again never reaches the site", async () => {
    await servePage("/once", article("Once"));
    await servePage("/cover.png", png([10, 10, 10]), { contentType: "image/png" });
    const member = await signedInUser();
    const todo = await member.createTodo("read later");
    const comment = await member.comment(todo.id, `${linkSite.url}/once`);

    const first = await previewOf(member, comment.id);
    const again = await previewOf(member, comment.id);

    expect(again).toEqual(first);
    expect((await siteRequests()).map((request) => request.path)).toEqual(["/once", "/cover.png"]);
  });

  it("keeps a member's previews and pictures from every other member, like the comments they come from", async () => {
    await servePage("/private", article("Private"));
    await servePage("/cover.png", png([1, 2, 3]), { contentType: "image/png" });
    const owner = await signedInUser();
    const other = await signedInUser();
    const todo = await owner.createTodo("read later");
    const comment = await owner.comment(todo.id, `${linkSite.url}/private`);
    const preview = await previewOf(owner, comment.id);

    const res = await other.request(`/api/v1/comments/${comment.id}/link-preview`);
    const image = await other.request(preview!.image!);

    expect(res.status).toBe(404);
    expect(image.status).toBe(404);
    expect((await owner.request(preview!.image!)).status).toBe(200);
  });

  it("refuses to be asked without signing in", async () => {
    const res = await fetch(`${baseUrl}/api/v1/comments/1/link-preview`);
    expect(res.status).toBe(401);
  });

  it("shows nothing for a comment without a link, and nothing for a link it must not fetch, without requesting it", async () => {
    const sitePort = new URL(linkSite.url).port;
    const member = await signedInUser();
    const todo = await member.createTodo("read later");
    const plain = await member.comment(todo.id, "no link here");
    const local = await member.comment(todo.id, `http://localhost:${sitePort}/rain`);
    const own = await member.comment(todo.id, `${baseUrl}/api/v1/todos`);

    for (const comment of [plain, local, own])
      expect(await previewOf(member, comment.id)).toBeNull();
    expect(await siteRequests()).toEqual([]);
  });

  it("reads a Shift_JIS page, as many Japanese sites still are", async () => {
    await servePage(
      "/sjis",
      Buffer.concat([
        Buffer.from("<html><head><title>"),
        Buffer.from([0x93, 0xfa, 0x96, 0x7b]),
        Buffer.from("</title></head></html>"),
      ]),
      { contentType: "text/html; charset=Shift_JIS" },
    );
    const member = await signedInUser();
    const todo = await member.createTodo("read later");
    const comment = await member.comment(todo.id, `${linkSite.url}/sjis`);

    expect(await previewOf(member, comment.id)).toEqual({
      url: `${linkSite.url}/sjis`,
      title: "日本",
      image: null,
    });
  });

  it("remembers that a page failed for a day, so a broken site is not asked on every view, and tries again after", async () => {
    await servePage("/flaky", "down", { status: 503 });
    const member = await signedInUser();
    const todo = await member.createTodo("read later");
    const comment = await member.comment(todo.id, `${linkSite.url}/flaky`);
    expect(await previewOf(member, comment.id)).toBeNull();
    await servePage("/flaky", article("Back up", ""));

    expect(await previewOf(member, comment.id)).toBeNull();
    expect((await siteRequests()).map((request) => request.path)).toEqual(["/flaky"]);

    ageLinkPreviewDirectly(comment.id, 25);
    expect((await previewOf(member, comment.id))?.title).toBe("Back up");
  });

  it("follows an edit to a new link and deletes the old picture, so a stale picture is neither shown nor kept", async () => {
    await servePage("/before", article("Before", "/before.png"));
    await servePage("/before.png", png([200, 0, 0]), { contentType: "image/png" });
    await servePage("/after", article("After", "/after.png"));
    await servePage("/after.png", png([0, 200, 0]), { contentType: "image/png" });
    const member = await signedInUser();
    const todo = await member.createTodo("read later");
    const comment = await member.comment(todo.id, `${linkSite.url}/before`);
    const before = await previewOf(member, comment.id);

    expect((await member.editComment(comment.id, `now ${linkSite.url}/after`)).status).toBe(200);
    const after = await previewOf(member, comment.id);

    expect(after?.title).toBe("After");
    expect(stored(imageIdOf(after))).toBe(true);
    expect(stored(imageIdOf(before))).toBe(false);
    expect((await member.request(before!.image!)).status).toBe(404);
  });

  it("stops serving a deleted comment's picture at once and deletes it at the daily cleanup", async () => {
    await servePage("/gone", article("Gone"));
    await servePage("/cover.png", png([5, 5, 5]), { contentType: "image/png" });
    const member = await signedInUser();
    const todo = await member.createTodo("read later");
    const kept = await member.comment(todo.id, `${linkSite.url}/gone`);
    const removed = await member.comment(todo.id, `again ${linkSite.url}/gone`);
    const keptPreview = await previewOf(member, kept.id);
    const removedPreview = await previewOf(member, removed.id);

    expect((await member.deleteComment(removed.id)).status).toBe(204);

    expect((await member.request(removedPreview!.image!)).status).toBe(404);
    await runCron(DAILY, new Date());
    expect(stored(imageIdOf(removedPreview))).toBe(false);
    expect(stored(imageIdOf(keptPreview))).toBe(true);
    expect((await member.request(keptPreview!.image!)).status).toBe(200);
  });

  it("deletes a preview at the daily cleanup once an edit removed its link, even if nobody opened the comment again", async () => {
    await servePage("/edited", article("Edited"));
    await servePage("/cover.png", png([9, 9, 9]), { contentType: "image/png" });
    const member = await signedInUser();
    const todo = await member.createTodo("read later");
    const comment = await member.comment(todo.id, `${linkSite.url}/edited`);
    const preview = await previewOf(member, comment.id);

    await member.editComment(comment.id, "no link any more");
    await runCron(DAILY, new Date());

    expect(stored(imageIdOf(preview))).toBe(false);
  });
});
