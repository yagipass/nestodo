import {
  Fragment,
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
  type ClipboardEvent,
  type DragEvent,
  type KeyboardEvent,
  type PointerEvent,
  type ReactNode,
} from "react";
import { base64Of, commentImageFrom } from "./avatar-image";
import { MAX_COMMENT_IMAGES, type CommentImage } from "./comment-images";
import { Icon } from "./icons";
import type { LinkPreview } from "./link-previews";
import { problemOf } from "./problem";
import type { Sync } from "./sync";
import {
  byDay,
  isPostKey,
  soleLinkOf,
  type Attachment,
  type Comment,
  type Entry,
  type TimelineItem,
} from "./thread";
import { clampThreadWidth, maxThreadWidth, MIN_THREAD_WIDTH } from "./thread-width";
import { linkLabel } from "./title";
import { Tokens } from "./tokens";
import { MAX_COMMENT_LENGTH } from "./todos";

const FETCH_DELAY = 150;

const NO_LINKS = [] as const;

const RESIZE_STEP = 16;

type MarkdownView = typeof import("./markdown-view").Markdown;

let markdownView: MarkdownView | null = null;

function loadMarkdownView() {
  return import("./markdown-view").then(({ Markdown }) => (markdownView = Markdown));
}

const EVENT_LABELS = { created: "Created", completed: "Completed", reopened: "Reopened" } as const;

const EVENT_ICONS = { created: "add", completed: "tick", reopened: "reopen" } as const;

let attachments = 0;

export type Crumb = { key: string; title: string; icon: ReactNode };

type Props = {
  todoKey: string;
  title: string;
  path: Crumb[];
  done: boolean;
  serverId: number | null;
  query: string;
  sync: Sync;
  editable: boolean;
  focusRequest: number;
  width: number;
  onResize: (width: number, settled: boolean) => void;
  draft: string;
  onDraft: (key: string, update: (current: string) => string) => void;
  attached: readonly Attachment[];
  onAttached: (
    key: string,
    update: (current: readonly Attachment[]) => readonly Attachment[],
  ) => void;
  onCount: (key: string, delta: number) => void;
  onCheck: (key: string) => void;
  onCrumb: (key: string) => void;
  onBack: () => void;
  onClose: () => void;
};

function composingKey(event: KeyboardEvent) {
  return event.nativeEvent.isComposing || event.nativeEvent.keyCode === 229;
}

function isSubmit(event: KeyboardEvent) {
  const { key, shiftKey, altKey } = event;
  return isPostKey({ key, shiftKey, altKey, isComposing: composingKey(event) });
}

async function timelineOf(id: number) {
  const res = await fetch(`/api/v1/todos/${id}/timeline`, {
    headers: { Accept: "application/json" },
  });
  if (!res.ok) throw new Error(`timeline failed with ${res.status}`);
  return ((await res.json()) as { items: TimelineItem[] }).items;
}

async function uploadCommentImage(file: Blob) {
  const image = await commentImageFrom(file)
    .then(base64Of)
    .catch(() => null);
  if (image === null) throw new Error("The image could not be read.");
  const res = await fetch("/api/v1/comment-images", {
    method: "POST",
    headers: { Accept: "application/json", "Content-Type": "application/json" },
    body: JSON.stringify({ image }),
  }).catch(() => null);
  if (!res?.ok) throw new Error(await problemOf(res, "Could not add the image."));
  return ((await res.json()) as { image: CommentImage }).image;
}

const linkPreviews = new Map<string, Promise<LinkPreview | null>>();

function mayHaveLink(body: string) {
  return /https:\/\//i.test(body);
}

function linkPreviewOf(id: number, body: string) {
  const key = `${id}\n${body}`;
  let preview = linkPreviews.get(key);
  if (!preview) {
    preview = fetch(`/api/v1/comments/${id}/link-preview`, {
      headers: { Accept: "application/json" },
    })
      .then(async (res) => {
        if (!res.ok) throw new Error(`link preview failed with ${res.status}`);
        return ((await res.json()) as { preview: LinkPreview | null }).preview;
      })
      .catch(() => {
        linkPreviews.delete(key);
        return null;
      });
    linkPreviews.set(key, preview);
  }
  return preview;
}

function pathOf(url: string) {
  const rest = url.slice(url.indexOf("://") + 3);
  const at = rest.search(/[/?#]/);
  const path = at < 0 ? "" : rest.slice(at);
  return path === "" || path === "/" ? null : path;
}

function LinkCard({
  id,
  body,
  sole,
  waiting,
}: {
  id: number;
  body: string;
  sole: string | null;
  waiting: boolean;
}) {
  const key = `${id}\n${body}`;
  const fetches = !waiting && mayHaveLink(body);
  const [loaded, setLoaded] = useState<{ key: string; preview: LinkPreview | null } | null>(null);

  useEffect(() => {
    if (!fetches) return;
    let gone = false;
    linkPreviewOf(id, body).then(
      (preview) => {
        if (!gone) setLoaded({ key: `${id}\n${body}`, preview });
      },
      () => {},
    );
    return () => {
      gone = true;
    };
  }, [id, body, fetches]);

  const current = loaded?.key === key ? loaded : null;
  const preview = current?.preview ?? null;
  const url = preview?.url ?? sole;
  if (url === null) return null;
  const loading = waiting || (fetches && current === null);
  const host = linkLabel(url);
  const title = preview?.title ?? null;
  const detail = loading || title !== null ? host : pathOf(url);
  return (
    <a
      className="link-card"
      href={url}
      target="_blank"
      rel="noreferrer"
      aria-busy={loading || undefined}
    >
      {preview?.image ? (
        <img className="link-card-image" src={preview.image} alt="" loading="lazy" />
      ) : (
        <span className="link-card-tile" aria-hidden="true">
          <Icon name="chain" size={16} />
        </span>
      )}
      <span className="link-card-text">
        {loading ? (
          <span className="link-card-placeholder" aria-hidden="true" />
        ) : (
          <span className="link-card-title">{title ?? host}</span>
        )}
        {detail !== null && <span className="link-card-host">{detail}</span>}
      </span>
      <span className="link-card-open" aria-hidden="true">
        <Icon name="link" size={16} />
      </span>
    </a>
  );
}

function imageFiles(files: FileList) {
  return [...files].filter((file) => file.type.startsWith("image/"));
}

function imageCount(count: number) {
  return count === 1 ? "1 image" : `${count} images`;
}

function CommentImages({
  urls,
  onOpen,
}: {
  urls: readonly string[];
  onOpen: (url: string) => void;
}) {
  if (urls.length === 0) return null;
  return (
    <div className="thread-images">
      {urls.map((url, index) => (
        <button
          key={url}
          type="button"
          className="thread-image"
          aria-label={`Open image ${index + 1} of ${urls.length}`}
          onClick={() => onOpen(url)}
        >
          <img src={url} alt="" loading="lazy" />
        </button>
      ))}
    </div>
  );
}

function ImageDialog({ url, onClose }: { url: string; onClose: () => void }) {
  const dialog = useRef<HTMLDialogElement>(null);

  useLayoutEffect(() => {
    dialog.current?.showModal();
  }, []);

  return (
    <dialog
      ref={dialog}
      className="image-view"
      aria-label="Image"
      onClose={onClose}
      onClick={() => dialog.current?.close()}
    >
      <img src={url} alt="" />
      <button
        type="button"
        className="icon-button image-view-close"
        aria-label="Close image"
        autoFocus
      >
        <Icon name="close" size={18} />
      </button>
    </dialog>
  );
}

function Body({
  text,
  query,
  view: View,
}: {
  text: string;
  query: string;
  view: MarkdownView | null;
}) {
  if (View) return <View text={text} query={query} />;
  return (
    <div className="thread-text">
      <p>
        <Tokens text={text} query={query} links={NO_LINKS} />
      </p>
    </div>
  );
}

function DeleteDialog({
  comment,
  onConfirm,
  onClose,
}: {
  comment: Comment;
  onConfirm: () => void;
  onClose: () => void;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  const action = useRef<HTMLButtonElement>(null);

  useLayoutEffect(() => {
    dialog.current?.showModal();
    action.current?.focus();
  }, []);

  return (
    <dialog
      ref={dialog}
      className="confirm"
      aria-labelledby="delete-comment-title"
      onClose={onClose}
    >
      <h2 id="delete-comment-title">Delete this comment?</h2>
      <p className="confirm-quote">{comment.body || imageCount(comment.images.length)}</p>
      <div className="confirm-actions">
        <button type="button" className="pill" onClick={() => dialog.current?.close()}>
          Cancel
        </button>
        <button ref={action} type="button" className="pill danger" onClick={onConfirm}>
          Delete
        </button>
      </div>
    </dialog>
  );
}

function ThreadResizer({
  width,
  onResize,
}: {
  width: number;
  onResize: (width: number, settled: boolean) => void;
}) {
  const [viewport, setViewport] = useState(() => document.documentElement.clientWidth);
  const [dragging, setDragging] = useState(false);
  const drag = useRef<{ x: number; from: number; to: number; moved: boolean } | null>(null);
  const shown = clampThreadWidth(width, viewport);

  useEffect(() => {
    const measure = () => setViewport(document.documentElement.clientWidth);
    window.addEventListener("resize", measure);
    return () => window.removeEventListener("resize", measure);
  }, []);

  useLayoutEffect(() => {
    const style = document.documentElement.style;
    style.setProperty("--thread-width", `${shown}px`);
    return () => {
      style.removeProperty("--thread-width");
    };
  }, [shown]);

  function onPointerDown(event: PointerEvent<HTMLDivElement>) {
    if (event.button !== 0) return;
    event.preventDefault();
    event.currentTarget.setPointerCapture(event.pointerId);
    drag.current = { x: event.clientX, from: shown, to: shown, moved: false };
    setDragging(true);
  }

  function onPointerMove(event: PointerEvent<HTMLDivElement>) {
    const current = drag.current;
    if (!current) return;
    const to = clampThreadWidth(current.from + current.x - event.clientX, viewport);
    if (to === current.to) return;
    current.to = to;
    current.moved = true;
    onResize(to, false);
  }

  function onLostPointerCapture() {
    const current = drag.current;
    if (!current) return;
    drag.current = null;
    setDragging(false);
    if (current.moved) onResize(current.to, true);
  }

  function onKeyDown(event: KeyboardEvent<HTMLDivElement>) {
    if (event.altKey || event.metaKey || event.ctrlKey) return;
    const step =
      event.key === "ArrowLeft" ? RESIZE_STEP : event.key === "ArrowRight" ? -RESIZE_STEP : 0;
    if (step === 0) return;
    event.preventDefault();
    const to = clampThreadWidth(shown + step, viewport);
    if (to !== shown) onResize(to, true);
  }

  return (
    <div
      className={dragging ? "thread-resize dragging" : "thread-resize"}
      role="separator"
      aria-orientation="vertical"
      aria-label="Resize comments"
      aria-valuemin={MIN_THREAD_WIDTH}
      aria-valuemax={maxThreadWidth(viewport)}
      aria-valuenow={shown}
      tabIndex={0}
      onPointerDown={onPointerDown}
      onPointerMove={onPointerMove}
      onLostPointerCapture={onLostPointerCapture}
      onKeyDown={onKeyDown}
    />
  );
}

export function ThreadPane({
  todoKey,
  title,
  path,
  done,
  serverId,
  query,
  sync,
  editable,
  focusRequest,
  width,
  onResize,
  draft,
  onDraft,
  attached,
  onAttached,
  onCount,
  onCheck,
  onCrumb,
  onBack,
  onClose,
}: Props) {
  const [items, setItems] = useState<TimelineItem[] | null>(null);
  const [loadFailed, setLoadFailed] = useState(false);
  const [local, setLocal] = useState<Entry[]>([]);
  const [editing, setEditing] = useState<{ id: number; body: string; hasImages: boolean } | null>(
    null,
  );
  const [deleting, setDeleting] = useState<Comment | null>(null);
  const [viewing, setViewing] = useState<string | null>(null);
  const [saving, setSaving] = useState<ReadonlyMap<number, number>>(() => new Map());
  const [problem, setProblem] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const list = useRef<HTMLOListElement>(null);
  const composer = useRef<HTMLTextAreaElement>(null);
  const picker = useRef<HTMLInputElement>(null);
  const shownDone = useRef(done);
  const counter = useRef(0);
  const mutations = useRef(0);
  const [view, setView] = useState(() => markdownView);

  useEffect(() => {
    if (view) return;
    let gone = false;
    loadMarkdownView().then(
      (loaded) => {
        if (!gone) setView(() => loaded);
      },
      () => {},
    );
    return () => {
      gone = true;
    };
  }, [view]);

  useEffect(() => {
    if (serverId === null) {
      setItems([{ type: "event", kind: "created", at: new Date().toISOString() }]);
      return;
    }
    const stale = new AbortController();
    const timer = setTimeout(() => {
      const seen = mutations.current;
      timelineOf(serverId).then(
        (latest) => {
          if (stale.signal.aborted) return;
          if (mutations.current !== seen) {
            setReload((n) => n + 1);
            return;
          }
          setItems(latest);
          setLoadFailed(false);
          setLocal((entries) => entries.filter((entry) => entry.type === "pending"));
        },
        () => {
          if (!stale.signal.aborted) setLoadFailed(true);
        },
      );
    }, FETCH_DELAY);
    return () => {
      stale.abort();
      clearTimeout(timer);
    };
  }, [serverId, reload]);

  useEffect(() => {
    const refresh = () => {
      if (document.visibilityState === "visible" && !sync.pending) setReload((n) => n + 1);
    };
    window.addEventListener("focus", refresh);
    document.addEventListener("visibilitychange", refresh);
    return () => {
      window.removeEventListener("focus", refresh);
      document.removeEventListener("visibilitychange", refresh);
    };
  }, [sync]);

  useEffect(() => {
    if (shownDone.current === done) return;
    shownDone.current = done;
    setLocal((entries) => [
      ...entries,
      { type: "event", kind: done ? "completed" : "reopened", at: new Date().toISOString() },
    ]);
  }, [done]);

  useEffect(() => {
    if (focusRequest === 0) return;
    const area = composer.current;
    area?.focus();
    area?.setSelectionRange(area.value.length, area.value.length);
  }, [focusRequest]);

  const entries: Entry[] = items === null ? [] : [...items, ...local];
  const days = byDay(entries, new Date());
  const written = entries.some((entry) => entry.type !== "event");
  const uploading = attached.some((attachment) => attachment.image === null);
  const drafted = draft.trim() !== "" || attached.length > 0;
  const postable = editable && !uploading && drafted;
  const name = title || "Untitled";

  useLayoutEffect(() => {
    const element = list.current;
    if (element) element.scrollTop = element.scrollHeight;
  }, [entries.length]);

  function attach(files: readonly File[]) {
    if (!editable || files.length === 0) return;
    const room = Math.max(0, MAX_COMMENT_IMAGES - attached.length);
    setProblem(
      files.length > room ? `A comment can have up to ${MAX_COMMENT_IMAGES} images` : null,
    );
    for (const file of files.slice(0, room)) {
      attachments += 1;
      const key = `attachment${attachments}`;
      const preview = URL.createObjectURL(file);
      onAttached(todoKey, (current) => [...current, { key, preview, image: null }]);
      uploadCommentImage(file).then(
        (image) =>
          onAttached(todoKey, (current) =>
            current.map((attachment) =>
              attachment.key === key ? { ...attachment, image } : attachment,
            ),
          ),
        (error: unknown) => {
          URL.revokeObjectURL(preview);
          onAttached(todoKey, (current) => current.filter((attachment) => attachment.key !== key));
          setProblem(error instanceof Error ? error.message : "Could not add the image.");
        },
      );
    }
  }

  function detach(attachment: Attachment) {
    URL.revokeObjectURL(attachment.preview);
    onAttached(todoKey, (current) => current.filter((other) => other.key !== attachment.key));
  }

  function onPaste(event: ClipboardEvent<HTMLTextAreaElement>) {
    const files = imageFiles(event.clipboardData.files);
    if (files.length === 0 || event.clipboardData.types.includes("text/plain")) return;
    event.preventDefault();
    attach(files);
  }

  function onDragOver(event: DragEvent<HTMLFormElement>) {
    if (editable && event.dataTransfer.types.includes("Files")) event.preventDefault();
  }

  function onDrop(event: DragEvent<HTMLFormElement>) {
    if (!editable || !event.dataTransfer.types.includes("Files")) return;
    event.preventDefault();
    const files = imageFiles(event.dataTransfer.files);
    if (files.length === 0) setProblem("Only images can be added");
    else attach(files);
  }

  function post() {
    if (!postable) return false;
    const body = draft.trim();
    const sent = attached;
    counter.current += 1;
    const key = `pending${counter.current}`;
    const settled = () =>
      setLocal((current) =>
        current.filter((entry) => !(entry.type === "pending" && entry.key === key)),
      );
    const previews = sent.map((attachment) => attachment.preview);
    setLocal((current) => [
      ...current,
      { type: "pending", key, body, at: new Date().toISOString(), images: previews },
    ]);
    onDraft(todoKey, () => "");
    onAttached(todoKey, () => []);
    setProblem(null);
    onCount(todoKey, 1);
    mutations.current += 1;
    sync
      .comment(
        todoKey,
        body,
        sent.flatMap((attachment) => (attachment.image ? [attachment.image.id] : [])),
      )
      .then(
        (comment) => {
          mutations.current += 1;
          settled();
          setItems((current) => [...(current ?? []), { type: "comment", ...comment }]);
          for (const preview of previews) URL.revokeObjectURL(preview);
        },
        () => {
          settled();
          onCount(todoKey, -1);
          onDraft(todoKey, (current) => (current === "" ? body : current));
          onAttached(todoKey, (current) => (current.length === 0 ? sent : current));
        },
      );
    return true;
  }

  function save() {
    if (!editing || !editable) return;
    const body = editing.body.trim();
    if (body === "" && !editing.hasImages) return;
    const { id } = editing;
    setEditing(null);
    setItems(
      (current) =>
        current?.map((item) =>
          item.type === "comment" && item.id === id ? { ...item, body } : item,
        ) ?? null,
    );
    mutations.current += 1;
    const pending = (change: number) =>
      setSaving((current) => {
        const next = new Map(current);
        const left = (next.get(id) ?? 0) + change;
        if (left === 0) next.delete(id);
        else next.set(id, left);
        return next;
      });
    pending(1);
    sync.editComment(id, body).then(
      (comment) => {
        mutations.current += 1;
        setItems(
          (current) =>
            current?.map((item) =>
              item.type === "comment" && item.id === id ? { type: "comment", ...comment } : item,
            ) ?? null,
        );
        pending(-1);
      },
      () => pending(-1),
    );
  }

  function remove(comment: Comment) {
    setDeleting(null);
    setItems(
      (current) =>
        current?.filter((item) => !(item.type === "comment" && item.id === comment.id)) ?? null,
    );
    onCount(todoKey, -1);
    mutations.current += 1;
    sync.deleteComment(comment.id).then(
      () => {
        mutations.current += 1;
      },
      () => {},
    );
  }

  function onComposerKeyDown(event: KeyboardEvent<HTMLTextAreaElement>) {
    if (composingKey(event)) return;
    if (isSubmit(event)) {
      event.preventDefault();
      post();
    } else if (event.key === "Escape") {
      event.preventDefault();
      onBack();
    }
  }

  function onEditKeyDown(event: KeyboardEvent<HTMLTextAreaElement>) {
    if (composingKey(event)) return;
    if (isSubmit(event)) {
      event.preventDefault();
      save();
    } else if (event.key === "Escape") {
      event.preventDefault();
      setEditing(null);
    }
  }

  return (
    <aside className="thread" aria-label={`Comments on ${name}`}>
      <ThreadResizer width={width} onResize={onResize} />
      <header className="thread-head">
        <div className="thread-heading">
          {path.length > 0 && (
            <p className="thread-path">
              {path.map((crumb, index) => (
                <Fragment key={crumb.key}>
                  {index > 0 && " › "}
                  <button type="button" className="thread-crumb" onClick={() => onCrumb(crumb.key)}>
                    {crumb.icon && <span className="thread-path-icon">{crumb.icon}</span>}
                    {crumb.title}
                  </button>
                </Fragment>
              ))}
            </p>
          )}
          <div className={done ? "thread-title done" : "thread-title"}>
            <button
              type="button"
              className="thread-check"
              aria-label={`Mark ${name} as ${done ? "not done" : "done"}`}
              aria-pressed={done}
              data-tip={done ? "Reopen" : "Mark done"}
              disabled={!editable}
              onClick={() => onCheck(todoKey)}
            >
              <Icon name={done ? "completed" : "done"} size={18} />
            </button>
            <h2>{name}</h2>
          </div>
        </div>
        <button
          type="button"
          className="icon-button"
          aria-label="Close comments"
          data-tip="Close (Esc)"
          onClick={onClose}
        >
          <Icon name="close" size={18} />
        </button>
      </header>

      <ol ref={list} className="thread-log" aria-busy={items === null}>
        {loadFailed && items === null && (
          <li className="thread-notice">
            Couldn't load the comments.
            <button type="button" className="text-button" onClick={() => setReload((n) => n + 1)}>
              Try again
            </button>
          </li>
        )}
        {days.map((day, dayIndex) => (
          <li key={`${day.label}-${dayIndex}`} className="thread-day">
            <h3 className="thread-date">{day.label}</h3>
            <ol>
              {day.entries.map(({ entry, time }, index) => {
                if (entry.type === "event") {
                  return (
                    <li key={`event-${index}`} className={`thread-event ${entry.kind}`}>
                      <span className="thread-node" aria-hidden="true">
                        <Icon name={EVENT_ICONS[entry.kind]} size={10} strokeWidth={3.5} />
                      </span>
                      <span>
                        <strong>{EVENT_LABELS[entry.kind]}</strong> ·{" "}
                        <time dateTime={entry.at}>{time}</time>
                      </span>
                    </li>
                  );
                }
                if (entry.type === "pending") {
                  return (
                    <li key={entry.key} className="thread-comment pending">
                      <span className="thread-dot" aria-hidden="true" />
                      <div className="thread-comment-body">
                        <p className="thread-comment-meta">Sending…</p>
                        {entry.body !== "" && <Body text={entry.body} query={query} view={view} />}
                        <CommentImages urls={entry.images} onOpen={setViewing} />
                      </div>
                    </li>
                  );
                }
                const edit = editing?.id === entry.id ? editing : null;
                const sole = soleLinkOf(entry.body);
                return (
                  <li
                    key={entry.id}
                    className={entry.via === "mcp" ? "thread-comment mcp" : "thread-comment"}
                  >
                    {entry.via === "mcp" ? (
                      <span className="thread-node" aria-hidden="true">
                        <Icon name="bot" size={12} />
                      </span>
                    ) : (
                      <span className="thread-dot" aria-hidden="true" />
                    )}
                    <div className="thread-comment-body">
                      <p className="thread-comment-meta">
                        {entry.via === "mcp" && (
                          <>
                            <span className="thread-via">via MCP</span>
                            <span aria-hidden="true">·</span>
                          </>
                        )}
                        <time dateTime={entry.at}>{time}</time>
                        {entry.editedAt && <span>(edited)</span>}
                        {editable && !edit && (
                          <span className="thread-actions">
                            <button
                              type="button"
                              className="icon-button"
                              aria-label="Edit this comment"
                              onClick={() =>
                                setEditing({
                                  id: entry.id,
                                  body: entry.body,
                                  hasImages: entry.images.length > 0,
                                })
                              }
                            >
                              <Icon name="edit" size={15} />
                            </button>
                            <button
                              type="button"
                              className="icon-button"
                              aria-label="Delete this comment"
                              onClick={() => setDeleting(entry)}
                            >
                              <Icon name="trash" size={15} />
                            </button>
                          </span>
                        )}
                      </p>
                      {edit ? (
                        <div className="thread-edit">
                          <textarea
                            aria-label="Edit the comment"
                            value={edit.body}
                            maxLength={MAX_COMMENT_LENGTH}
                            rows={3}
                            autoFocus
                            onChange={(event) => setEditing({ ...edit, body: event.target.value })}
                            onKeyDown={onEditKeyDown}
                          />
                          <div className="thread-edit-actions">
                            <button type="button" className="pill" onClick={() => setEditing(null)}>
                              Cancel
                            </button>
                            <button
                              type="button"
                              className="pill primary"
                              disabled={edit.body.trim() === "" && !edit.hasImages}
                              onClick={save}
                            >
                              Save
                            </button>
                          </div>
                        </div>
                      ) : sole !== null ? (
                        <LinkCard
                          id={entry.id}
                          body={entry.body}
                          sole={sole}
                          waiting={saving.has(entry.id)}
                        />
                      ) : (
                        <>
                          {entry.body !== "" && (
                            <Body text={entry.body} query={query} view={view} />
                          )}
                          {!saving.has(entry.id) && mayHaveLink(entry.body) && (
                            <LinkCard id={entry.id} body={entry.body} sole={null} waiting={false} />
                          )}
                        </>
                      )}
                      <CommentImages
                        urls={entry.images.map((image) => image.url)}
                        onOpen={setViewing}
                      />
                    </div>
                  </li>
                );
              })}
            </ol>
          </li>
        ))}
        {items !== null && !written && (
          <li className="thread-notice">Nothing written yet. Note what you did or found.</li>
        )}
      </ol>

      <form
        className="thread-compose"
        onSubmit={(event) => {
          event.preventDefault();
          post();
        }}
        onDragOver={onDragOver}
        onDrop={onDrop}
      >
        <div className="thread-compose-box">
          {attached.length > 0 && (
            <ul className="thread-attachments" aria-label="Images to post">
              {attached.map((attachment) => (
                <li
                  key={attachment.key}
                  className={attachment.image ? "thread-attachment" : "thread-attachment uploading"}
                  aria-busy={attachment.image === null}
                >
                  <img src={attachment.preview} alt="" />
                  <button
                    type="button"
                    className="thread-attachment-remove"
                    aria-label="Remove image"
                    onClick={() => detach(attachment)}
                  >
                    <Icon name="close" size={12} strokeWidth={3} />
                  </button>
                </li>
              ))}
            </ul>
          )}
          <textarea
            ref={composer}
            aria-label="Add a comment"
            placeholder="Add to the log…"
            value={draft}
            readOnly={!editable}
            maxLength={MAX_COMMENT_LENGTH}
            rows={2}
            onChange={(event) => {
              const value = event.target.value;
              onDraft(todoKey, () => value);
            }}
            onKeyDown={onComposerKeyDown}
            onPaste={onPaste}
          />
          <div className="thread-compose-foot">
            <input
              ref={picker}
              type="file"
              accept="image/*"
              multiple
              hidden
              onChange={(event) => {
                attach([...(event.target.files ?? [])]);
                event.target.value = "";
              }}
            />
            <button
              type="button"
              className="icon-button"
              aria-label="Add images"
              disabled={!editable || attached.length >= MAX_COMMENT_IMAGES}
              onClick={() => picker.current?.click()}
            >
              <Icon name="image" size={18} />
            </button>
            <button
              type="submit"
              className="pill primary"
              data-tip="Post (Enter)"
              disabled={!postable}
            >
              Post
            </button>
          </div>
        </div>
        {problem && (
          <p className="thread-problem" role="alert">
            {problem}
          </p>
        )}
      </form>

      {deleting && (
        <DeleteDialog
          comment={deleting}
          onConfirm={() => remove(deleting)}
          onClose={() => setDeleting(null)}
        />
      )}
      {viewing && <ImageDialog url={viewing} onClose={() => setViewing(null)} />}
    </aside>
  );
}
