import { describe, expect, it } from "vite-plus/test";
import { signedInUser } from "./helpers";

describe("the Back link", () => {
  it("takes Stats and Settings back to the todos, so leaving them does not depend on knowing the logo does that", async () => {
    const client = await signedInUser();

    for (const path of ["/stats?tz=UTC", "/settings"]) {
      const res = await client.request(path);
      expect(res.status, path).toBe(200);
      const links = (await res.text()).match(/<a [^>]*>/g) ?? [];
      expect(
        links.filter((link) => link.includes('aria-label="Back"')),
        path,
      ).toEqual([expect.stringContaining('href="/"')]);
    }
  });
});
