import { describe, expect, it } from "vitest";
import { ApiError, send } from "./client";

const json = (status: number, body: unknown) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });

describe("send", () => {
  it("returns the data", async () => {
    expect(await send(async () => ({ data: { ok: 1 }, response: json(200, {}) }))).toEqual({ ok: 1 });
  });

  it("turns a problem into an ApiError with its detail", async () => {
    const problem = { type: "urn:x", title: "Conflict", status: 409, detail: "The database is not empty" };
    await expect(send(async () => ({ error: problem, response: json(409, problem) }))).rejects.toMatchObject({ status: 409, message: "The database is not empty" });
  });

  it("says when the service cannot be reached", async () => {
    await expect(
      send(async () => {
        throw new TypeError("Failed to fetch");
      }),
    ).rejects.toBeInstanceOf(ApiError);
  });
});
