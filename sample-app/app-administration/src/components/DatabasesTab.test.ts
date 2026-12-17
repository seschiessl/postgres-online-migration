import { flushPromises, mount } from "@vue/test-utils";
import { afterEach, describe, expect, it, vi } from "vitest";
import DatabasesTab from "./DatabasesTab.vue";

// A service that is connected to one database only, like the administration service of one environment.
const stats = {
  alias: "source",
  sizeBytes: 3 * 1024 ** 3,
  tables: [
    { name: "message", rows: 1200000, exact: false, totalBytes: 2 * 1024 ** 3 },
    { name: "app_user", rows: 20000, exact: false, totalBytes: 4 * 1024 ** 2 },
  ],
  sequences: [{ name: "message_id_seq", lastValue: 1200000 }],
};
const fake = vi.fn(async (input: Request | string | URL) => {
  const url = new URL(input instanceof Request ? input.url : String(input), "http://localhost");
  const path = url.pathname.replace("/api/v1", "");
  const reply = (status: number, body: unknown) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
  if (path === "/databases/source/stats") return reply(200, stats);
  if (path.startsWith("/databases/")) return reply(404, { type: "urn:x", title: "Unknown database", status: 404, detail: "No database 'target' is configured" });
  if (path === "/seed-runs")
    return reply(200, [
      { id: "11111111-1111-1111-1111-111111111111", database: "source", status: "completed", request: {}, startedAt: "2026-11-19T10:00:00Z", finishedAt: "2026-11-19T10:01:30Z", rowsWritten: { message: 100, app_user: 5 }, bytesWritten: 2048 },
    ]);
  return reply(404, {});
});

afterEach(() => vi.unstubAllGlobals());

describe("DatabasesTab", () => {
  it("shows the database that is configured and says so for the one that is not", async () => {
    vi.stubGlobal("fetch", fake);
    const wrapper = mount(DatabasesTab, { attachTo: document.body });
    await flushPromises();
    const text = wrapper.text();
    expect(text).toContain("3.0 GB");
    expect(text).toContain("message");
    expect(text).toContain("1,200,000");
    expect(text).toContain("Not available here: No database 'target' is configured");
    expect(text).toContain("completed");
    expect(text).toContain("1 min 30 s");
    // seed and reset are offered for the database that exists only
    const buttons = wrapper.findAll("button").map((b) => b.text());
    expect(buttons.filter((t) => t === "Seed…")).toHaveLength(1);
    expect(buttons.filter((t) => t === "Reset…")).toHaveLength(1);
    wrapper.unmount();
  });
});
