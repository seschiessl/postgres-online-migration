import { beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError, connection, send } from "./client";

const json = (status: number, body: unknown, headers: Record<string, string> = {}) =>
  new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json", ...headers } });

function result<T>(response: Response, data?: T, error?: unknown) {
  return { data, error, response };
}

beforeEach(() => {
  connection.frozen = false;
  connection.unreachable = false;
  connection.retryIn = 0;
});

describe("send", () => {
  it("returns the data of a successful call", async () => {
    const data = await send(async () => result(json(200, { id: 1 }), { id: 1 }));
    expect(data).toEqual({ id: 1 });
  });

  it("turns a problem into an ApiError with its detail", async () => {
    const problem = { type: "urn:mailbox:problem:not-found", title: "Message not found", status: 404, detail: "No message 7" };
    await expect(send(async () => result(json(404, problem), undefined, problem))).rejects.toMatchObject({
      status: 404,
      message: "No message 7",
    });
  });

  it("sends a write that was refused for the freeze again, after Retry-After", async () => {
    const sleep = vi.fn(async () => {});
    const call = vi
      .fn()
      .mockResolvedValueOnce(result(json(503, { title: "Writes are frozen", status: 503 }, { "Retry-After": "3" })))
      .mockResolvedValueOnce(result(json(201, { id: 5 }), { id: 5 }));
    const data = await send(call, { sleep });
    expect(data).toEqual({ id: 5 });
    expect(call).toHaveBeenCalledTimes(2);
    expect(sleep).toHaveBeenCalledTimes(3); // one second at a time, so the page can count down
    expect(connection.frozen).toBe(true);
    expect(connection.retryIn).toBe(0);
  });

  it("gives up when the freeze lasts longer than it waits", async () => {
    const sleep = vi.fn(async () => {});
    const call = vi.fn().mockResolvedValue(result(json(503, { title: "Writes are frozen", status: 503 }, { "Retry-After": "5" })));
    await expect(send(call, { sleep, maxWaitMs: 1000 })).rejects.toMatchObject({ status: 503 });
    expect(call).toHaveBeenCalledTimes(1);
    expect(sleep).not.toHaveBeenCalled();
  });

  it("does not repeat a call that got no answer (it may have happened)", async () => {
    const call = vi.fn().mockRejectedValue(new TypeError("Failed to fetch"));
    await expect(send(call)).rejects.toBeInstanceOf(ApiError);
    expect(call).toHaveBeenCalledTimes(1);
    expect(connection.unreachable).toBe(true);
  });
});
