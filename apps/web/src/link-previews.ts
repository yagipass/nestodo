import { markdown, type Block, type Inline } from "./markdown";
import { avatarTypeOf, withoutUnsafeCharacters, type AvatarType } from "./profiles";

export const LINK_PREVIEW_TIMEOUT = 5_000;
export const MAX_REDIRECTS = 3;
export const MAX_PAGE_BYTES = 512 * 1024;
export const MAX_PREVIEW_IMAGE_BYTES = 2 * 1024 * 1024;
export const MAX_PREVIEW_IMAGE_EDGE = 4096;
export const MAX_PREVIEW_TITLE_LENGTH = 200;
export const RETRY_FAILED_PREVIEW_HOURS = 24;
export const LINK_PREVIEW_USER_AGENT = "Mozilla/5.0 (compatible; NestodoLinkPreview/1.0)";

const PRIVATE_SUFFIXES = [
  "localhost",
  "localdomain",
  "local",
  "internal",
  "intranet",
  "lan",
  "home",
  "corp",
  "home.arpa",
];

const IMAGE_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

export type Reach = { blockedHosts: readonly string[]; allowedOrigin?: string | null };

export type Fetcher = (url: string, init: RequestInit) => Promise<Response>;

export type PreviewImage = { bytes: Uint8Array; type: AvatarType };

export type FetchedPreview = { title: string | null; image: PreviewImage | null };

export type LinkPreview = { url: string; title: string | null; image: string | null };

export function isLinkPreviewImageId(id: string) {
  return IMAGE_ID.test(id);
}

export function linkPreviewImageUrl(id: string) {
  return `/api/v1/link-preview-images/${id}`;
}

export function presentLinkPreview(row: {
  url: string;
  title: string | null;
  imageId: string | null;
  failed: boolean;
}): LinkPreview | null {
  if (row.failed) return null;
  return {
    url: row.url,
    title: row.title,
    image: row.imageId === null ? null : linkPreviewImageUrl(row.imageId),
  };
}

function firstLinkIn(nodes: readonly Inline[]): string | null {
  for (const node of nodes) {
    if (node.type === "link") return node.href;
    if (node.type === "strong" || node.type === "em" || node.type === "del") {
      const found = firstLinkIn(node.children);
      if (found !== null) return found;
    }
  }
  return null;
}

function firstLinkOfBlocks(blocks: readonly Block[]): string | null {
  for (const block of blocks) {
    let found: string | null = null;
    if (block.type === "paragraph" || block.type === "heading") found = firstLinkIn(block.children);
    else if (block.type === "quote") found = firstLinkOfBlocks(block.children);
    else if (block.type === "list") {
      for (const item of block.items) {
        found = firstLinkOfBlocks(item);
        if (found !== null) break;
      }
    }
    if (found !== null) return found;
  }
  return null;
}

export function firstLinkOf(body: string) {
  return firstLinkOfBlocks(markdown(body));
}

function hostOf(url: URL) {
  return url.hostname.toLowerCase().replace(/\.$/, "");
}

export function previewTarget(link: string, { blockedHosts, allowedOrigin }: Reach): URL | null {
  if (!URL.canParse(link)) return null;
  const url = new URL(link);
  url.hash = "";
  if (url.username !== "" || url.password !== "") return null;
  if (allowedOrigin && url.origin === allowedOrigin) return url;
  if (url.protocol !== "https:" || url.port !== "") return null;
  const host = hostOf(url);
  if (!host.includes(".") || host.startsWith("[") || /^[\d.]+$/.test(host)) return null;
  if (PRIVATE_SUFFIXES.some((suffix) => host === suffix || host.endsWith(`.${suffix}`)))
    return null;
  if (blockedHosts.some((blocked) => blocked.toLowerCase().replace(/\.$/, "") === host))
    return null;
  return url;
}

const NAMED_ENTITIES: Record<string, string> = {
  amp: "&",
  lt: "<",
  gt: ">",
  quot: '"',
  apos: "'",
  nbsp: " ",
};

function decodeEntities(text: string) {
  return text.replace(
    /&(?:#(\d{1,7})|#[xX]([0-9a-fA-F]{1,6})|([a-zA-Z]+));?/g,
    (whole, decimal: string | undefined, hex: string | undefined, name: string | undefined) => {
      if (name !== undefined) return NAMED_ENTITIES[name.toLowerCase()] ?? whole;
      const code = decimal !== undefined ? Number(decimal) : parseInt(hex!, 16);
      const valid = code > 0 && code <= 0x10ffff && (code < 0xd800 || code > 0xdfff);
      return valid ? String.fromCodePoint(code) : "�";
    },
  );
}

export function cleanText(text: string, maxLength: number) {
  const cleaned = withoutUnsafeCharacters(text).replace(/\s+/g, " ").trim();
  if (cleaned === "") return null;
  const graphemes = Array.from(new Intl.Segmenter().segment(cleaned), (part) => part.segment);
  return graphemes.length <= maxLength ? cleaned : `${graphemes.slice(0, maxLength - 1).join("")}…`;
}

type Tag = { name: string; closing: boolean; attributes: Map<string, string>; end: number };

const SPACE = /\s/;

function readTag(html: string, open: number): Tag | null {
  let at = open + 1;
  const closing = html[at] === "/";
  if (closing) at += 1;
  const name = /^[a-zA-Z][^\s/>]*/.exec(html.slice(at, at + 64))?.[0];
  if (name === undefined) return null;
  at += name.length;
  const attributes = new Map<string, string>();
  while (at < html.length) {
    const char = html[at];
    if (char === ">") return { name: name.toLowerCase(), closing, attributes, end: at + 1 };
    if (char === "/" || SPACE.test(char)) {
      at += 1;
      continue;
    }
    let nameEnd = at + 1;
    while (nameEnd < html.length && !/[\s/>=]/.test(html[nameEnd])) nameEnd += 1;
    const attribute = html.slice(at, nameEnd).toLowerCase();
    at = nameEnd;
    while (at < html.length && SPACE.test(html[at])) at += 1;
    let value = "";
    if (html[at] === "=") {
      at += 1;
      while (at < html.length && SPACE.test(html[at])) at += 1;
      const quote = html[at];
      if (quote === '"' || quote === "'") {
        const close = html.indexOf(quote, at + 1);
        if (close < 0) return null;
        value = html.slice(at + 1, close);
        at = close + 1;
      } else {
        let valueEnd = at;
        while (valueEnd < html.length && !/[\s>]/.test(html[valueEnd])) valueEnd += 1;
        value = html.slice(at, valueEnd);
        at = valueEnd;
      }
    }
    if (!attributes.has(attribute)) attributes.set(attribute, decodeEntities(value));
  }
  return null;
}

function closingTagAt(html: string, name: string, from: number) {
  const pattern = new RegExp(`</${name}[\\s/>]`, "gi");
  pattern.lastIndex = from;
  return pattern.exec(html)?.index ?? -1;
}

const RAW_TEXT = new Set(["script", "style", "noscript", "template", "textarea", "xmp"]);

function headOf(html: string) {
  const metas = new Map<string, string>();
  let title: string | null = null;
  let at = 0;
  while (true) {
    const open = html.indexOf("<", at);
    if (open < 0) break;
    if (html.startsWith("<!--", open)) {
      const close = html.indexOf("-->", open + 4);
      if (close < 0) break;
      at = close + 3;
      continue;
    }
    const tag = readTag(html, open);
    if (tag === null) {
      at = open + 1;
      continue;
    }
    at = tag.end;
    if (tag.closing) {
      if (tag.name === "head") break;
      continue;
    }
    if (tag.name === "body") break;
    if (tag.name === "meta") {
      const key = (tag.attributes.get("property") ?? tag.attributes.get("name"))?.toLowerCase();
      const content = tag.attributes.get("content");
      if (key !== undefined && content !== undefined && !metas.has(key)) metas.set(key, content);
    } else if (tag.name === "title" || RAW_TEXT.has(tag.name)) {
      const close = closingTagAt(html, tag.name, at);
      if (close < 0) break;
      if (tag.name === "title" && title === null) title = decodeEntities(html.slice(at, close));
      at = close;
    }
  }
  return { metas, title };
}

function firstOf(metas: Map<string, string>, keys: readonly string[]) {
  for (const key of keys) {
    const value = metas.get(key)?.trim();
    if (value) return value;
  }
  return null;
}

export function pageDetails(html: string, page: URL) {
  const { metas, title } = headOf(html);
  const shownTitle = firstOf(metas, ["og:title", "twitter:title"]) ?? title;
  const image = firstOf(metas, [
    "og:image",
    "og:image:url",
    "og:image:secure_url",
    "twitter:image",
    "twitter:image:src",
  ]);
  return {
    title: shownTitle === null ? null : cleanText(shownTitle, MAX_PREVIEW_TITLE_LENGTH),
    image: image !== null && URL.canParse(image, page) ? new URL(image, page).href : null,
  };
}

function charsetIn(text: string | null) {
  return /charset\s*=\s*["']?([\w.:-]+)/i.exec(text ?? "")?.[1] ?? null;
}

function bomCharset(bytes: Uint8Array) {
  if (bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf) return "utf-8";
  if (bytes[0] === 0xfe && bytes[1] === 0xff) return "utf-16be";
  if (bytes[0] === 0xff && bytes[1] === 0xfe) return "utf-16le";
  return null;
}

export function decodePage(bytes: Uint8Array, contentType: string | null) {
  const start = String.fromCharCode(...bytes.subarray(0, 1024));
  const declared = /<meta[^>]+charset\s*=\s*["']?([\w.:-]+)/i.exec(start)?.[1] ?? null;
  for (const label of [bomCharset(bytes), charsetIn(contentType), declared]) {
    if (label === null) continue;
    try {
      return new TextDecoder(label).decode(bytes);
    } catch {
      continue;
    }
  }
  return new TextDecoder().decode(bytes);
}

function uint24(bytes: Uint8Array, at: number) {
  return bytes[at] | (bytes[at + 1] << 8) | (bytes[at + 2] << 16);
}

export function imageSizeOf(bytes: Uint8Array, type: AvatarType) {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  if (type === "image/png") {
    if (bytes.length < 24) return null;
    return { width: view.getUint32(16), height: view.getUint32(20) };
  }
  if (type === "image/webp") {
    if (bytes.length < 30) return null;
    const chunk = String.fromCharCode(...bytes.subarray(12, 16));
    if (chunk === "VP8X") return { width: uint24(bytes, 24) + 1, height: uint24(bytes, 27) + 1 };
    if (chunk === "VP8 ")
      return {
        width: view.getUint16(26, true) & 0x3fff,
        height: view.getUint16(28, true) & 0x3fff,
      };
    if (chunk === "VP8L") {
      const bits = view.getUint32(21, true);
      return { width: (bits & 0x3fff) + 1, height: ((bits >>> 14) & 0x3fff) + 1 };
    }
    return null;
  }
  let at = 2;
  while (at + 9 <= bytes.length) {
    if (bytes[at] !== 0xff) return null;
    const marker = bytes[at + 1];
    if (marker === 0xff) {
      at += 1;
      continue;
    }
    if (marker === 0x01 || (marker >= 0xd0 && marker <= 0xd8)) {
      at += 2;
      continue;
    }
    const isFrame = marker >= 0xc0 && marker <= 0xcf && ![0xc4, 0xc8, 0xcc].includes(marker);
    if (isFrame) return { width: view.getUint16(at + 7), height: view.getUint16(at + 5) };
    at += 2 + view.getUint16(at + 2);
  }
  return null;
}

async function readUpTo(body: ReadableStream<Uint8Array> | null, max: number) {
  if (body === null) return { bytes: new Uint8Array(0), complete: true };
  const reader = body.getReader();
  const bytes = new Uint8Array(max);
  let size = 0;
  while (true) {
    const { done, value } = await reader.read();
    if (done) return { bytes: bytes.subarray(0, size), complete: true };
    if (size + value.length > max) {
      bytes.set(value.subarray(0, max - size), size);
      await reader.cancel().catch(() => {});
      return { bytes, complete: false };
    }
    bytes.set(value, size);
    size += value.length;
  }
}

type Options = Reach & { fetch: Fetcher; timeout?: number };

async function follow(link: URL, accept: string, options: Options, signal: AbortSignal) {
  let url = link;
  for (let hop = 0; hop <= MAX_REDIRECTS; hop += 1) {
    const res = await options.fetch(url.href, {
      redirect: "manual",
      headers: { Accept: accept, "User-Agent": LINK_PREVIEW_USER_AGENT },
      signal,
    });
    if (res.status < 300 || res.status > 399) return { res, url };
    await res.body?.cancel().catch(() => {});
    const location = res.headers.get("Location");
    if (location === null || !URL.canParse(location, url)) return null;
    const next = previewTarget(new URL(location, url).href, options);
    if (next === null) return null;
    url = next;
  }
  return null;
}

function isHtml(contentType: string | null) {
  return /^\s*(text\/html|application\/xhtml\+xml)\s*(;|$)/i.test(contentType ?? "");
}

async function fetchImage(link: string, options: Options): Promise<PreviewImage | null> {
  const target = previewTarget(link, options);
  if (target === null) return null;
  const signal = AbortSignal.timeout(options.timeout ?? LINK_PREVIEW_TIMEOUT);
  const found = await follow(target, "image/png,image/jpeg,image/webp", options, signal);
  if (found === null) return null;
  if (!found.res.ok) {
    await found.res.body?.cancel().catch(() => {});
    return null;
  }
  const { bytes, complete } = await readUpTo(found.res.body, MAX_PREVIEW_IMAGE_BYTES);
  if (!complete) return null;
  const type = avatarTypeOf(bytes);
  if (type === null) return null;
  const size = imageSizeOf(bytes, type);
  if (size === null) return null;
  const fits = [size.width, size.height].every(
    (edge) => edge > 0 && edge <= MAX_PREVIEW_IMAGE_EDGE,
  );
  return fits ? { bytes, type } : null;
}

export async function fetchLinkPreview(
  target: URL,
  options: Options,
): Promise<FetchedPreview | null> {
  const signal = AbortSignal.timeout(options.timeout ?? LINK_PREVIEW_TIMEOUT);
  const page = await follow(target, "text/html,application/xhtml+xml", options, signal);
  if (page === null) return null;
  const contentType = page.res.headers.get("Content-Type");
  if (!page.res.ok || !isHtml(contentType)) {
    await page.res.body?.cancel().catch(() => {});
    return null;
  }
  const { bytes } = await readUpTo(page.res.body, MAX_PAGE_BYTES);
  const details = pageDetails(decodePage(bytes, contentType), page.url);
  const image =
    details.image === null ? null : await fetchImage(details.image, options).catch(() => null);
  if (details.title === null && image === null) return null;
  return { title: details.title, image };
}
