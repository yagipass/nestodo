import { describe, expect, it } from "vite-plus/test";
import {
  decodePage,
  fetchLinkPreview,
  firstLinkOf,
  imageSizeOf,
  LINK_PREVIEW_USER_AGENT,
  MAX_PAGE_BYTES,
  MAX_PREVIEW_IMAGE_BYTES,
  MAX_PREVIEW_IMAGE_EDGE,
  MAX_PREVIEW_TITLE_LENGTH,
  MAX_REDIRECTS,
  pageDetails,
  presentLinkPreview,
  previewTarget,
  type Fetcher,
} from "./link-previews";

const OWN_HOST = "todo.example.net";
const reach = { blockedHosts: [OWN_HOST] };

function bytesOf(...parts: (number[] | string)[]) {
  return Uint8Array.from(
    parts.flatMap((part) =>
      typeof part === "string" ? Array.from(part, (char) => char.charCodeAt(0)) : part,
    ),
  );
}

function uint32(value: number) {
  return [(value >>> 24) & 0xff, (value >>> 16) & 0xff, (value >>> 8) & 0xff, value & 0xff];
}

function uint16(value: number) {
  return [(value >>> 8) & 0xff, value & 0xff];
}

function pngOf(width: number, height: number) {
  return bytesOf(
    [0x89],
    "PNG\r\n\x1a\n",
    uint32(13),
    "IHDR",
    uint32(width),
    uint32(height),
    [8, 2, 0, 0, 0],
    uint32(0),
  );
}

function jpegOf(width: number, height: number) {
  return bytesOf(
    [0xff, 0xd8, 0xff, 0xe0],
    uint16(16),
    "JFIF\0",
    Array<number>(9).fill(0),
    [0xff, 0xc0],
    uint16(17),
    [8],
    uint16(height),
    uint16(width),
    Array<number>(10).fill(0),
  );
}

function webp(chunk: string, header: number[]) {
  return bytesOf("RIFF", [0, 0, 0, 0], "WEBP", chunk, [0, 0, 0, 0], header);
}

type Call = { url: string; headers: Record<string, string>; redirect: RequestRedirect | undefined };

function site(pages: Record<string, () => Response>) {
  const calls: Call[] = [];
  const fetch: Fetcher = async (url, init) => {
    calls.push({
      url,
      headers: init.headers as Record<string, string>,
      redirect: init.redirect,
    });
    const page = pages[url];
    return page ? page() : new Response("missing", { status: 404 });
  };
  return { calls, fetch, options: { ...reach, fetch } };
}

function html(body: string, contentType = "text/html; charset=utf-8") {
  return () => new Response(body, { headers: { "Content-Type": contentType } });
}

function image(bytes: Uint8Array, contentType = "image/png") {
  return () =>
    new Response(bytes.slice().buffer as ArrayBuffer, { headers: { "Content-Type": contentType } });
}

function redirect(location: string) {
  return () => new Response(null, { status: 302, headers: { Location: location } });
}

const ARTICLE = "https://news.example.com/article";

const ARTICLE_PAGE = `<!doctype html><html><head>
<meta property="og:title" content="Rain all week">
<meta property="og:image" content="/cover.png">
</head><body>…</body></html>`;

describe("firstLinkOf", () => {
  it("finds the first link as the comment shows it, bare or labelled, nested in a list or emphasis, so the card matches what the reader sees first", () => {
    expect(
      firstLinkOf(
        "Notes:\n\n- `https://code.example.com` is code\n- **see [the docs](https://docs.example.com/a)**\n\nhttps://later.example.com",
      ),
    ).toBe("https://docs.example.com/a");
    expect(firstLinkOf("> quoted https://quoted.example.com then more")).toBe(
      "https://quoted.example.com",
    );
  });

  it("finds nothing in a comment without a link, so no request is made for it", () => {
    expect(firstLinkOf("bought milk")).toBeNull();
    expect(firstLinkOf("```\nhttps://in-code.example.com\n```")).toBeNull();
  });
});

describe("previewTarget", () => {
  it("accepts an https link on a public host, dropping the fragment the server never sends", () => {
    expect(previewTarget("https://example.com/a?b=c#d", reach)?.href).toBe(
      "https://example.com/a?b=c",
    );
  });

  it("refuses http, since a page read in the clear can be swapped on the way", () => {
    expect(previewTarget("http://example.com/", reach)).toBeNull();
  });

  it("refuses local and private hosts in every spelling, so a comment cannot make the server read the machine or network it runs on", () => {
    for (const link of [
      "https://localhost/",
      "https://app.localhost/",
      "https://127.0.0.1/",
      "https://2130706433/",
      "https://0x7f.1/",
      "https://[::1]/",
      "https://10.0.0.1/",
      "https://router/",
      "https://printer.local/",
      "https://metadata.google.internal/",
      "https://nas.home.arpa/",
      "https://localhost./",
    ])
      expect(previewTarget(link, reach), link).toBeNull();
  });

  it("refuses a link with a user name or password, which would send credentials and can disguise its real host", () => {
    expect(previewTarget("https://example.com@evil.example/", reach)).toBeNull();
    expect(previewTarget("https://user:pass@example.com/", reach)).toBeNull();
  });

  it("refuses a port other than the default, so the server cannot be used to probe other services", () => {
    expect(previewTarget("https://example.com:8443/", reach)).toBeNull();
    expect(previewTarget("https://example.com:443/", reach)?.href).toBe("https://example.com/");
  });

  it("refuses Nestodo's own host in any case, so the server never fetches itself", () => {
    expect(previewTarget(`https://${OWN_HOST}/api/v1/todos`, reach)).toBeNull();
    expect(previewTarget("https://TODO.example.net./", reach)).toBeNull();
  });

  it("lets through only the one origin a test names, and still never a link with credentials", () => {
    const test = { blockedHosts: [], allowedOrigin: "http://127.0.0.1:4000" };
    expect(previewTarget("http://127.0.0.1:4000/page", test)?.href).toBe(
      "http://127.0.0.1:4000/page",
    );
    expect(previewTarget("http://127.0.0.1:4001/page", test)).toBeNull();
    expect(previewTarget("http://user@127.0.0.1:4000/page", test)).toBeNull();
  });
});

describe("pageDetails", () => {
  const page = new URL("https://news.example.com/2026/article");

  it("reads the Open Graph title and image, resolving a relative image against the page", () => {
    expect(pageDetails(ARTICLE_PAGE, page)).toEqual({
      title: "Rain all week",
      image: "https://news.example.com/cover.png",
    });
  });

  it("falls back to the Twitter card and then the page title, which many sites have instead", () => {
    expect(
      pageDetails(
        `<head><title>Plain title</title><meta name="twitter:image" content="https://cdn.example.com/t.jpg"></head>`,
        page,
      ),
    ).toEqual({ title: "Plain title", image: "https://cdn.example.com/t.jpg" });
    expect(
      pageDetails(`<head><meta name="twitter:title" content="Card title"><title>x</title>`, page)
        .title,
    ).toBe("Card title");
  });

  it("reads attributes in any order and quoting, as real pages write them", () => {
    expect(
      pageDetails(
        `<HEAD><META content='Quoted' PROPERTY=og:title /><meta content=/a.png property="og:image">`,
        page,
      ),
    ).toEqual({ title: "Quoted", image: "https://news.example.com/a.png" });
  });

  it("ignores tags in comments, scripts and the body, which the page does not mean as its preview", () => {
    expect(
      pageDetails(
        `<head><!-- <meta property="og:title" content="commented"> -->
<script>document.write('<meta property="og:title" content="scripted">')</script>
</head><body><meta property="og:title" content="in body"></body>`,
        page,
      ),
    ).toEqual({ title: null, image: null });
  });

  it("decodes entities and removes line breaks and direction overrides, so a title shows as one honest line", () => {
    expect(
      pageDetails(
        `<meta property="og:title" content="Tom &amp; Jerry&#39;s &#x1F600;\n‮gpj.exe">`,
        page,
      ).title,
    ).toBe("Tom & Jerry's 😀 gpj.exe");
  });

  it("shortens a very long title, so one page cannot fill the thread", () => {
    const title = pageDetails(
      `<meta property="og:title" content="${"a".repeat(1000)}">`,
      page,
    ).title!;
    expect(title).toHaveLength(MAX_PREVIEW_TITLE_LENGTH);
    expect(title.endsWith("…")).toBe(true);
  });
});

describe("decodePage", () => {
  const shiftJis = bytesOf("<title>", [0x93, 0xfa, 0x96, 0x7b], "</title>");

  it("reads a Shift_JIS page named by its header or its meta tag, as many Japanese sites still are", () => {
    expect(decodePage(shiftJis, "text/html; charset=Shift_JIS")).toBe("<title>日本</title>");
    expect(decodePage(bytesOf('<meta charset="shift_jis">', [...shiftJis]), "text/html")).toContain(
      "日本",
    );
  });

  it("falls back to UTF-8 when the page names a charset nobody knows, rather than failing the preview", () => {
    expect(
      decodePage(new TextEncoder().encode("<title>日本</title>"), "text/html; charset=nope"),
    ).toBe("<title>日本</title>");
  });
});

describe("imageSizeOf", () => {
  it("reads the size of PNG, JPEG and every kind of WebP without decoding the picture", () => {
    expect(imageSizeOf(pngOf(1200, 630), "image/png")).toEqual({ width: 1200, height: 630 });
    expect(imageSizeOf(jpegOf(1200, 630), "image/jpeg")).toEqual({ width: 1200, height: 630 });
    expect(
      imageSizeOf(webp("VP8X", [0, 0, 0, 0, 0xaf, 0x04, 0x00, 0x75, 0x02, 0x00]), "image/webp"),
    ).toEqual({ width: 1200, height: 630 });
    expect(
      imageSizeOf(webp("VP8 ", [0, 0, 0, 0x9d, 0x01, 0x2a, 0xb0, 0x04, 0x76, 0x02]), "image/webp"),
    ).toEqual({ width: 1200, height: 630 });
    const lossless = (1199 | (629 << 14)) >>> 0;
    expect(
      imageSizeOf(
        webp("VP8L", [
          0x2f,
          lossless & 0xff,
          (lossless >>> 8) & 0xff,
          (lossless >>> 16) & 0xff,
          (lossless >>> 24) & 0xff,
          ...Array<number>(8).fill(0),
        ]),
        "image/webp",
      ),
    ).toEqual({ width: 1200, height: 630 });
  });
});

describe("fetchLinkPreview", () => {
  it("fetches the page and its image, sending no cookies, credentials or Nestodo's address", async () => {
    const cover = pngOf(1200, 630);
    const { calls, options } = site({
      [ARTICLE]: html(ARTICLE_PAGE),
      "https://news.example.com/cover.png": image(cover),
    });

    const preview = await fetchLinkPreview(new URL(ARTICLE), options);

    expect(preview).toEqual({ title: "Rain all week", image: { bytes: cover, type: "image/png" } });
    expect(calls.map((call) => call.url)).toEqual([ARTICLE, "https://news.example.com/cover.png"]);
    for (const call of calls) {
      expect(Object.keys(call.headers).sort()).toEqual(["Accept", "User-Agent"]);
      expect(call.headers["User-Agent"]).toBe(LINK_PREVIEW_USER_AGENT);
      expect(call.redirect).toBe("manual");
    }
    expect(LINK_PREVIEW_USER_AGENT).not.toContain(OWN_HOST);
  });

  it("follows a redirect to another public page, as short links do", async () => {
    const { options } = site({
      "https://short.example.com/x": redirect("https://news.example.com/article"),
      [ARTICLE]: html(`<meta property="og:title" content="Rain all week">`),
    });

    expect(await fetchLinkPreview(new URL("https://short.example.com/x"), options)).toEqual({
      title: "Rain all week",
      image: null,
    });
  });

  it("refuses a redirect to a local, private or own address before requesting it, so a public page cannot bounce the server inward", async () => {
    for (const location of [
      "https://127.0.0.1/",
      "http://news.example.com/",
      `https://${OWN_HOST}/api/v1/todos`,
      "https://printer.local/",
    ]) {
      const { calls, options } = site({ [ARTICLE]: redirect(location) });
      expect(await fetchLinkPreview(new URL(ARTICLE), options), location).toBeNull();
      expect(calls.map((call) => call.url)).toEqual([ARTICLE]);
    }
  });

  it(`gives up after ${MAX_REDIRECTS} redirects, so a loop cannot keep the server busy`, async () => {
    const pages: Record<string, () => Response> = {};
    for (let hop = 0; hop <= MAX_REDIRECTS + 1; hop += 1)
      pages[`https://loop.example.com/${hop}`] = redirect(`https://loop.example.com/${hop + 1}`);
    const { calls, options } = site(pages);

    expect(await fetchLinkPreview(new URL("https://loop.example.com/0"), options)).toBeNull();
    expect(calls).toHaveLength(MAX_REDIRECTS + 1);
  });

  it("shows nothing for a link that is not a web page, such as a file or an SVG", async () => {
    for (const contentType of ["application/pdf", "image/svg+xml", "application/json"]) {
      const { calls, options } = site({ [ARTICLE]: html(ARTICLE_PAGE, contentType) });
      expect(await fetchLinkPreview(new URL(ARTICLE), options), contentType).toBeNull();
      expect(calls).toHaveLength(1);
    }
  });

  it("shows nothing for a page that answers with an error", async () => {
    const { options } = site({
      [ARTICLE]: () =>
        new Response(ARTICLE_PAGE, { status: 403, headers: { "Content-Type": "text/html" } }),
    });
    expect(await fetchLinkPreview(new URL(ARTICLE), options)).toBeNull();
  });

  it("stops reading a huge page after its first part and cancels the rest, so one page cannot exhaust the server", async () => {
    let sent = 0;
    let cancelled = false;
    const chunk = new TextEncoder().encode(" ".repeat(64 * 1024));
    const { options } = site({
      [ARTICLE]: () =>
        new Response(
          new ReadableStream<Uint8Array>({
            start(controller) {
              controller.enqueue(
                new TextEncoder().encode(`<meta property="og:title" content="Big">`),
              );
            },
            pull(controller) {
              sent += chunk.length;
              controller.enqueue(chunk);
            },
            cancel() {
              cancelled = true;
            },
          }),
          { headers: { "Content-Type": "text/html" } },
        ),
    });

    expect(await fetchLinkPreview(new URL(ARTICLE), options)).toEqual({
      title: "Big",
      image: null,
    });
    expect(cancelled).toBe(true);
    expect(sent).toBeLessThanOrEqual(MAX_PAGE_BYTES + 2 * chunk.length);
  });

  it("keeps the title but drops an image that is really an SVG or a web page, so nothing the site sends can run as Nestodo", async () => {
    for (const disguised of [
      new TextEncoder().encode(
        `<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script></svg>`,
      ),
      new TextEncoder().encode("<html><script>alert(1)</script></html>"),
      bytesOf("GIF89a", [1, 0, 1, 0]),
    ]) {
      const { options } = site({
        [ARTICLE]: html(ARTICLE_PAGE),
        "https://news.example.com/cover.png": image(disguised, "image/png"),
      });
      expect(await fetchLinkPreview(new URL(ARTICLE), options)).toEqual({
        title: "Rain all week",
        image: null,
      });
    }
  });

  it("drops an image too heavy to store or too large to draw, which could stall the browser showing it", async () => {
    const heavy = new Uint8Array(MAX_PREVIEW_IMAGE_BYTES + 1);
    heavy.set(pngOf(100, 100));
    for (const picture of [heavy, pngOf(MAX_PREVIEW_IMAGE_EDGE + 1, 10), pngOf(0, 10)]) {
      const { options } = site({
        [ARTICLE]: html(ARTICLE_PAGE),
        "https://news.example.com/cover.png": image(picture),
      });
      expect((await fetchLinkPreview(new URL(ARTICLE), options))?.image).toBeNull();
    }
  });

  it("does not request an image on an http, local or own address, which the page may name to aim the server inward", async () => {
    for (const cover of [
      "http://news.example.com/c.png",
      "https://127.0.0.1/c.png",
      `https://${OWN_HOST}/c.png`,
    ]) {
      const { calls, options } = site({
        [ARTICLE]: html(
          `<meta property="og:title" content="t"><meta property="og:image" content="${cover}">`,
        ),
      });
      expect(await fetchLinkPreview(new URL(ARTICLE), options)).toEqual({
        title: "t",
        image: null,
      });
      expect(calls).toHaveLength(1);
    }
  });

  it("stops waiting for a site that does not answer in time, so a slow site cannot hold the request open", async () => {
    const fetch: Fetcher = (_url, init) =>
      new Promise((_resolve, reject) =>
        init.signal?.addEventListener("abort", () => reject(init.signal?.reason)),
      );

    await expect(
      fetchLinkPreview(new URL(ARTICLE), { ...reach, fetch, timeout: 20 }),
    ).rejects.toThrow();
  });

  it("shows nothing when the page has neither a title nor a picture", async () => {
    const { options } = site({ [ARTICLE]: html("<html><head></head><body>hi</body></html>") });
    expect(await fetchLinkPreview(new URL(ARTICLE), options)).toBeNull();
  });
});

describe("presentLinkPreview", () => {
  it("hides a preview that could not be fetched and serves a stored picture from Nestodo itself, never from the site", () => {
    expect(
      presentLinkPreview({ url: ARTICLE, title: "t", imageId: null, failed: true }),
    ).toBeNull();
    const id = "0b8e9c62-3f0a-4c7e-9a51-2d6f1e8b7c34";
    expect(presentLinkPreview({ url: ARTICLE, title: "t", imageId: id, failed: false })).toEqual({
      url: ARTICLE,
      title: "t",
      image: `/api/v1/link-preview-images/${id}`,
    });
  });
});
