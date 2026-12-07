import { defineScheduled } from "void";
import { purgeStaleLinkPreviews } from "../src/link-preview-service";

export const cron = "0 18 * * *";

export default defineScheduled(async () => {
  await purgeStaleLinkPreviews();
});
