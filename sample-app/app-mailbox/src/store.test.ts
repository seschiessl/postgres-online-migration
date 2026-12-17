import { beforeEach, describe, expect, it, vi } from "vitest";

// A small mailbox service in memory: the paths of the contract, the header X-Database, and the freeze.
const folders = [
  { id: 10, name: "Inbox", system: true, messageCount: 2 },
  { id: 11, name: "Sent", system: true, messageCount: 0 },
  { id: 12, name: "Trash", system: true, messageCount: 0 },
];
const messages = [
  { id: 1, folderId: 10, from: "a@example.org", subject: "Hello", receivedAt: "2026-01-01T10:00:00Z", read: false, starred: false, hasAttachments: false, sizeBytes: 10 },
  { id: 2, folderId: 10, from: "b@example.org", subject: "Again", receivedAt: "2026-01-02T10:00:00Z", read: true, starred: false, hasAttachments: false, sizeBytes: 10 },
];
let frozen = 0; // how many writes are refused before one is accepted
const writes: { method: string; url: string; body?: unknown }[] = [];

function reply(status: number, body?: unknown, headers: Record<string, string> = {}) {
  return new Response(body === undefined ? null : JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json", "X-Database": "source", ...headers },
  });
}

const service = vi.fn(async (input: Request | string | URL, init?: RequestInit) => {
  const request = input instanceof Request ? input : new Request(new URL(String(input), "http://localhost"), init);
  const url = new URL(request.url);
  const path = url.pathname.replace("/api/v1", "");
  if (request.method !== "GET") {
    if (frozen > 0) {
      frozen--;
      return reply(503, { type: "urn:mailbox:problem:write-freeze", title: "Writes are frozen", status: 503 }, { "Retry-After": "1" });
    }
    writes.push({ method: request.method, url: path, body: await request.json().catch(() => undefined) });
  }
  if (path === "/users/7") return reply(200, { id: 7, username: "anna", displayName: "Anna", createdAt: "2026-01-01T00:00:00Z" });
  if (path === "/users/7/mailbox")
    return reply(200, { userId: 7, address: "anna@mail.example", messageCount: 2, unreadCount: messages.filter((m) => !m.read).length, usedBytes: 20, quotaBytes: 1000 });
  if (path === "/users/7/folders") return reply(200, folders);
  if (path === "/users/7/labels") return reply(200, []);
  if (path === "/users/7/messages" && request.method === "GET") {
    const folderId = Number(url.searchParams.get("folderId"));
    return reply(200, { items: messages.filter((m) => m.folderId === folderId) });
  }
  if (path === "/users/7/messages" && request.method === "POST") return reply(201, { ...messages[0], id: 3, folderId: 11, recipients: [], labelIds: [], attachments: [] });
  const one = /^\/users\/7\/messages\/(\d+)$/.exec(path);
  if (one) {
    const message = messages.find((m) => m.id === Number(one[1]))!;
    if (request.method === "PATCH") Object.assign(message, writes.at(-1)?.body);
    return reply(200, { ...message, recipients: [], labelIds: [], attachments: [] });
  }
  return reply(404, { type: "urn:mailbox:problem:not-found", title: "Not found", status: 404 });
});

beforeEach(() => {
  vi.stubGlobal("fetch", service);
  vi.useFakeTimers({ shouldAdvanceTime: true });
  frozen = 0;
  writes.length = 0;
  Object.assign(messages[0]!, { read: false, starred: false });
});

describe("the store", () => {
  it("opens the inbox of a user with the counters", async () => {
    const { selectUser, state } = await import("./store");
    await selectUser(7);
    expect(state.user?.username).toBe("anna");
    expect(state.folderId).toBe(10);
    expect(state.messages.map((m) => m.id)).toEqual([1, 2]);
    expect(state.mailbox?.unreadCount).toBe(1);
  });

  it("reading a message marks it as read", async () => {
    const { selectUser, open, state } = await import("./store");
    await selectUser(7);
    await open(1);
    expect(writes).toEqual([{ method: "PATCH", url: "/users/7/messages/1", body: { read: true } }]);
    expect(state.selected?.read).toBe(true);
    expect(state.messages.find((m) => m.id === 1)?.read).toBe(true);
  });

  it("a write that meets the freeze waits and then goes through", async () => {
    const { connection } = await import("./api/client");
    const { selectUser, open, state } = await import("./store");
    await selectUser(7);
    frozen = 1;
    const opening = open(1);
    await vi.advanceTimersByTimeAsync(1500);
    await opening;
    expect(connection.frozen).toBe(true);
    expect(state.error).toBe("");
    expect(state.selected?.read).toBe(true);
    expect(connection.database).toBe("source");
  });

  it("writes a message into the folder Sent", async () => {
    const { selectUser, compose } = await import("./store");
    await selectUser(7);
    expect(await compose({ to: "bob@example.org", subject: "Hi", body: "Text" })).toBe(true);
    expect(writes[0]?.body).toMatchObject({
      from: "anna@mail.example",
      folderId: 11,
      read: true,
      subject: "Hi",
      recipients: [{ address: "bob@example.org", kind: "to" }],
    });
  });
});
