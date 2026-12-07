import { defineHandler } from "void";
import { requireUser } from "../../../../src/access";
import { linkPreviewImageOf } from "../../../../src/link-preview-service";
import { isLinkPreviewImageId } from "../../../../src/link-previews";

export const GET = defineHandler(async (c) => {
  const { email } = requireUser(c);
  const id = c.req.param("id") ?? "";
  const image = isLinkPreviewImageId(id) ? await linkPreviewImageOf(email, id) : null;
  if (!image) return c.json({ error: "not_found", message: "Image not found" }, 404);
  const headers = new Headers();
  image.writeHttpMetadata(headers);
  headers.set("Cache-Control", "private, max-age=31536000, immutable");
  headers.set("Content-Disposition", "attachment");
  headers.set("X-Content-Type-Options", "nosniff");
  return new Response(image.body, { headers });
});
