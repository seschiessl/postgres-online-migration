import createClient, { type Middleware } from "openapi-fetch";
import { reactive } from "vue";
import type { components, paths } from "./schema";

export type User = components["schemas"]["User"];
export type Mailbox = components["schemas"]["Mailbox"];
export type Folder = components["schemas"]["Folder"];
export type Label = components["schemas"]["Label"];
export type Message = components["schemas"]["Message"];
export type MessageSummary = components["schemas"]["MessageSummary"];
export type MessageCreate = components["schemas"]["MessageCreate"];
export type MessageUpdate = components["schemas"]["MessageUpdate"];
export type Status = components["schemas"]["Status"];

/**
 * What the page knows about the connection to the service. It is the point of the page for the experiments:
 * which database answers (`X-Database` of every response), and whether the writes are frozen for a switch-over.
 */
export const connection = reactive({
  /** The role of the database behind the service (`source`, `target`), from the last answer. */
  database: null as string | null,
  /** Writes are refused for a switch-over (the service answers 503 with Retry-After). Reads still work. */
  frozen: false,
  /** The last request did not get an answer at all. */
  unreachable: false,
  /** Seconds until a refused write is sent again, while one waits. */
  retryIn: 0,
});

export class ApiError extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

const observe: Middleware = {
  onResponse({ response }) {
    const database = response.headers.get("X-Database");
    if (database) connection.database = database;
    connection.unreachable = false;
  },
};

// Same origin as the page (nginx forwards /api to the service). Absolute, because a Request outside a browser needs it.
export const api = createClient<paths>({ baseUrl: `${globalThis.location?.origin ?? "http://localhost"}/api/v1` });
api.use(observe);

type Result<T> = { data?: T; error?: unknown; response: Response };

export interface SendOptions {
  /** How long a write that is refused for the freeze is retried, in milliseconds. */
  maxWaitMs?: number;
  sleep?: (ms: number) => Promise<void>;
}

const wait = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms));

function problemText(error: unknown, response: Response): string {
  const problem = error as { title?: string; detail?: string } | undefined;
  return problem?.detail ?? problem?.title ?? `${response.status} ${response.statusText}`.trim();
}

/**
 * Runs a call and returns its data. A write that is refused because the writes are frozen (503) did not happen, so it is
 * safe to send it again: it is, after the time of `Retry-After`, until `maxWaitMs` is over. For the user that is a pause
 * of a few seconds in which `connection.frozen` is set, not an error. Everything else that is not a 2xx is an {@link ApiError}.
 */
export async function send<T>(call: () => Promise<Result<T>>, options: SendOptions = {}): Promise<T> {
  const { maxWaitMs = 120_000, sleep = wait } = options;
  const started = Date.now();
  for (;;) {
    let result: Result<T>;
    try {
      result = await call();
    } catch {
      connection.unreachable = true;
      throw new ApiError(0, "The service cannot be reached.");
    }
    const { data, error, response } = result;
    if (response.status === 503) {
      const seconds = Math.max(1, Number(response.headers.get("Retry-After")) || 2);
      if (Date.now() - started + seconds * 1000 > maxWaitMs) {
        connection.retryIn = 0;
        throw new ApiError(503, "The writes are paused for a switch-over of the database. Try again in a moment.");
      }
      connection.frozen = true;
      for (let left = seconds; left > 0; left--) {
        connection.retryIn = left;
        await sleep(1000);
      }
      connection.retryIn = 0;
      continue;
    }
    if (!response.ok) throw new ApiError(response.status, problemText(error, response));
    return data as T;
  }
}

/** Reads the status of the service, which is how the page notices that the writes are frozen or the database has changed. */
export async function refreshStatus(): Promise<void> {
  try {
    const { data } = await api.GET("/ops/status");
    if (data) {
      connection.frozen = data.writeFreeze;
      if (data.database) connection.database = data.database;
    }
  } catch {
    connection.unreachable = true;
  }
}
