import { env as bindings } from "cloudflare:workers";
import { storage } from "void/storage";
import {
  fetchLinkPreview,
  firstLinkOf,
  presentLinkPreview,
  previewTarget,
  RETRY_FAILED_PREVIEW_HOURS,
  type FetchedPreview,
  type LinkPreview,
  type Reach,
} from "./link-previews";
import { MINUTE, sqliteTime } from "./time";

const KEYS_PER_DELETE = 1000;

const objectKey = (id: string) => `link-previews/${id}`;

function primary() {
  return bindings.DB.withSession("first-primary");
}

type Stored = {
  url: string | null;
  title: string | null;
  imageId: string | null;
  failed: number | null;
  fetchedAt: string | null;
};

const lookupSql = `SELECT comment.body, preview.url, preview.title, preview.image_id AS imageId, preview.failed, preview.fetched_at AS fetchedAt
FROM todo_comments AS comment
JOIN todos AS todo ON todo.id = comment.todo_id AND todo.user_id = comment.user_id
LEFT JOIN link_previews AS preview ON preview.comment_id = comment.id AND preview.user_id = comment.user_id
WHERE comment.user_id = ? AND comment.id = ?`;

const insertSql =
  "INSERT INTO link_previews (url, title, image_id, failed, fetched_at, comment_id, user_id) VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (comment_id) DO NOTHING";

const replaceSql =
  "UPDATE link_previews SET url = ?, title = ?, image_id = ?, failed = ?, fetched_at = ? WHERE comment_id = ? AND user_id = ? AND url = ? AND fetched_at = ? AND image_id IS ?";

async function forgetImages(ids: readonly string[]) {
  for (let start = 0; start < ids.length; start += KEYS_PER_DELETE) {
    await storage
      .delete(ids.slice(start, start + KEYS_PER_DELETE).map(objectKey))
      .catch((error) => console.error("Could not delete link preview images", error));
  }
}

function lookup(userId: string, commentId: number) {
  return primary().prepare(lookupSql).bind(userId, commentId).first<Stored & { body: string }>();
}

function shown(stored: Stored, link: string) {
  if (stored.url !== link || stored.fetchedAt === null) return null;
  return presentLinkPreview({
    url: stored.url,
    title: stored.title,
    imageId: stored.imageId,
    failed: Boolean(stored.failed),
  });
}

function isFresh(stored: Stored, link: string, now: Date) {
  if (stored.url !== link || stored.fetchedAt === null) return false;
  if (!stored.failed) return true;
  return stored.fetchedAt > sqliteTime(now.getTime() - RETRY_FAILED_PREVIEW_HOURS * 60 * MINUTE);
}

async function save(
  userId: string,
  commentId: number,
  link: string,
  previous: Stored,
  fetched: FetchedPreview | null,
  now: Date,
) {
  const imageId = fetched?.image ? crypto.randomUUID() : null;
  if (imageId !== null && fetched?.image)
    await storage.put(objectKey(imageId), fetched.image.bytes, {
      httpMetadata: { contentType: fetched.image.type },
    });
  const fields = [
    link,
    fetched?.title ?? null,
    imageId,
    fetched ? 0 : 1,
    sqliteTime(now.getTime()),
  ];
  const statement =
    previous.fetchedAt === null
      ? primary()
          .prepare(insertSql)
          .bind(...fields, commentId, userId)
      : primary()
          .prepare(replaceSql)
          .bind(...fields, commentId, userId, previous.url, previous.fetchedAt, previous.imageId);
  let changes: number;
  try {
    changes = (await statement.run()).meta.changes;
  } catch (error) {
    if (imageId !== null) await forgetImages([imageId]);
    throw error;
  }
  if (changes === 0) {
    if (imageId !== null) await forgetImages([imageId]);
    const current = await lookup(userId, commentId);
    return current ? shown(current, link) : null;
  }
  if (previous.imageId !== null) await forgetImages([previous.imageId]);
  return presentLinkPreview({
    url: link,
    title: fetched?.title ?? null,
    imageId,
    failed: fetched === null,
  });
}

export async function linkPreviewOf(
  userId: string,
  commentId: number,
  reach: Reach,
  now: Date,
): Promise<LinkPreview | null | undefined> {
  const stored = await lookup(userId, commentId);
  if (!stored) return undefined;
  const link = firstLinkOf(stored.body);
  const target = link === null ? null : previewTarget(link, reach);
  if (link === null || target === null) return null;
  if (isFresh(stored, link, now)) return shown(stored, link);
  const fetched = await fetchLinkPreview(target, {
    ...reach,
    fetch: (url, init) => fetch(url, init),
  }).catch(() => null);
  return save(userId, commentId, link, stored, fetched, now);
}

export async function linkPreviewImageOf(userId: string, id: string) {
  const found = await primary()
    .prepare(
      `SELECT 1 FROM link_previews AS preview
JOIN todo_comments AS comment ON comment.id = preview.comment_id AND comment.user_id = preview.user_id
WHERE preview.user_id = ? AND preview.image_id = ?`,
    )
    .bind(userId, id)
    .first();
  return found === null ? null : storage.get(objectKey(id));
}

const staleSql = `SELECT preview.comment_id AS commentId, preview.user_id AS userId, preview.url, preview.fetched_at AS fetchedAt, comment.body
FROM link_previews AS preview
LEFT JOIN todo_comments AS comment ON comment.id = preview.comment_id AND comment.user_id = preview.user_id
  AND (EXISTS (SELECT 1 FROM todos WHERE todos.id = comment.todo_id AND todos.user_id = comment.user_id)
    OR EXISTS (SELECT 1 FROM trashed_todos WHERE trashed_todos.id = comment.todo_id AND trashed_todos.user_id = comment.user_id))`;

export async function purgeStaleLinkPreviews() {
  const { results } = await bindings.DB.prepare(staleSql).all<{
    commentId: number;
    userId: string;
    url: string;
    fetchedAt: string;
    body: string | null;
  }>();
  const stale = results.filter((row) => row.body === null || firstLinkOf(row.body) !== row.url);
  if (stale.length === 0) return;
  const deleted = await bindings.DB.batch<{ imageId: string | null }>(
    stale.map((row) =>
      bindings.DB.prepare(
        "DELETE FROM link_previews WHERE comment_id = ? AND user_id = ? AND url = ? AND fetched_at = ? RETURNING image_id AS imageId",
      ).bind(row.commentId, row.userId, row.url, row.fetchedAt),
    ),
  );
  await forgetImages(
    deleted.flatMap((result) =>
      result.results.flatMap((row) => (row.imageId === null ? [] : [row.imageId])),
    ),
  );
}
