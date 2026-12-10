import { defineHandler } from "void";
import { requireUser } from "../../../src/access";
import { recentQuery } from "../../../src/todo-schemas";
import { recentOf } from "../../../src/todo-service";

export const GET = defineHandler.withValidator({ query: recentQuery })(async (c, { query }) => {
  const user = requireUser(c);
  return { items: await recentOf(user.email, query.limit) };
});
