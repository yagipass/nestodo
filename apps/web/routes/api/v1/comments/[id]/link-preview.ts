import { defineHandler } from "void";
import { env } from "void/env";
import { requireUser } from "../../../../../src/access";
import { linkPreviewOf } from "../../../../../src/link-preview-service";
import { commentIdParams } from "../../../../../src/todo-schemas";

export const GET = defineHandler.withValidator({ params: commentIdParams })(async (
  c,
  { params },
) => {
  const user = requireUser(c);
  const preview = await linkPreviewOf(
    user.email,
    params.id,
    {
      blockedHosts: [new URL(c.req.url).hostname],
      allowedOrigin:
        import.meta.env.DEV && env.LINK_PREVIEW_DEV_ORIGIN
          ? new URL(env.LINK_PREVIEW_DEV_ORIGIN).origin
          : null,
    },
    new Date(),
  );
  if (preview === undefined)
    return c.json({ error: "not_found", message: "Comment not found" }, 404);
  return c.json({ preview });
});
