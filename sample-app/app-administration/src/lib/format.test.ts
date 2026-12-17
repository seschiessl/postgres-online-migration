import { describe, expect, it } from "vitest";
import { formatBytes, formatLatency, formatSpan, percent } from "./format";

describe("format", () => {
  it("bytes", () => {
    expect(formatBytes(0)).toBe("0 B");
    expect(formatBytes(1536)).toBe("1.5 KB");
    expect(formatBytes(10 * 1024 ** 3)).toBe("10.0 GB");
    expect(formatBytes(undefined)).toBe("–");
  });

  it("latency", () => {
    expect(formatLatency(3.14159)).toBe("3.1 ms");
    expect(formatLatency(250)).toBe("250 ms");
    expect(formatLatency(1250)).toBe("1.25 s");
    expect(formatLatency(undefined)).toBe("–");
  });

  it("the span of a run", () => {
    expect(formatSpan("2026-11-19T10:00:00Z", "2026-11-19T10:00:42Z")).toBe("42 s");
    expect(formatSpan("2026-11-19T10:00:00Z", "2026-11-19T10:02:05Z")).toBe("2 min 5 s");
    expect(formatSpan("2026-11-19T10:00:00Z", "2026-11-19T12:30:00Z")).toBe("2 h 30 min");
    expect(formatSpan(undefined, undefined)).toBe("–");
  });

  it("the failure rate", () => {
    expect(percent(5, 1000)).toBe("0.50 %");
    expect(percent(0, 0)).toBe("–");
  });
});
