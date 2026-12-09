import { describe, expect, it } from "vite-plus/test";
import { signedInUser } from "./helpers";

describe("Sign out", () => {
  it("asks first instead of leaving for the Access logout, so a stray click in the account menu does not end the session", async () => {
    const client = await signedInUser();

    for (const path of ["/", "/stats?tz=UTC", "/settings"]) {
      const res = await client.request(path);
      expect(res.status, path).toBe(200);
      const html = await res.text();
      expect(html, path).not.toContain("/cdn-cgi/access/logout");
      const buttons = html.match(/<button [^>]*>(?:(?!<\/button>).)*<\/button>/gs) ?? [];
      expect(
        buttons.filter((button) => button.includes("Sign out")),
        path,
      ).toEqual([expect.stringContaining('aria-haspopup="dialog"')]);
    }
  });
});
