import createClient from "openapi-fetch";
import type { components, paths } from "./schema";

export type DatabaseStats = components["schemas"]["DatabaseStats"];
export type SeedRequest = components["schemas"]["SeedRequest"];
export type SeedRun = components["schemas"]["SeedRun"];
export type LoadRunRequest = components["schemas"]["LoadRunRequest"];
export type LoadRun = components["schemas"]["LoadRun"];
export type LoadScenario = components["schemas"]["LoadScenario"];
export type RunEvent = components["schemas"]["RunEvent"];
export type RunEventName = components["schemas"]["RunEventName"];
export type Verification = components["schemas"]["Verification"];
export type ConsistencyCheck = components["schemas"]["ConsistencyCheck"];
export type ConsistencyCheckRequest = components["schemas"]["ConsistencyCheckRequest"];

/** The phases of a migration, as the thesis records them in ereignisse.csv. */
export const EVENT_NAMES: RunEventName[] = [
  "lauf_start",
  "anfangskopie_start",
  "anfangskopie_ende",
  "schreibstopp",
  "lag_null",
  "umschalten_start",
  "umschalten_ende",
  "lauf_ende",
  "abbruch",
];

export class ApiError extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

// Same origin as the page (nginx forwards /api to the administration service). Absolute, because a Request outside a
// browser needs it.
export const api = createClient<paths>({
  baseUrl: `${globalThis.location?.origin ?? "http://localhost"}/api/v1`,
  // Looked up at the time of the call, not when the module is loaded (a test replaces it).
  fetch: (request) => globalThis.fetch(request),
});

type Result<T> = { data?: T; error?: unknown; response: Response };

function problemText(error: unknown, response: Response): string {
  const problem = error as { title?: string; detail?: string } | undefined;
  return problem?.detail ?? problem?.title ?? `${response.status} ${response.statusText}`.trim();
}

/** Runs a call and returns its data; anything that is not a 2xx is an {@link ApiError} with the text of the problem. */
export async function send<T>(call: () => Promise<Result<T>>): Promise<T> {
  let result: Result<T>;
  try {
    result = await call();
  } catch {
    throw new ApiError(0, "The administration service cannot be reached.");
  }
  if (!result.response.ok) throw new ApiError(result.response.status, problemText(result.error, result.response));
  return result.data as T;
}

/** The address of a file of the service (CSV): the browser downloads it, nginx forwards it. */
export const fileUrl = (path: string) => `/api/v1${path}`;
