# app-administration

The web page of the administration of the mailbox application of the thesis *Unterbrechungsfreie Live-Migration von PostgreSQL-Datenbanken*: the interface of [service-administration](/sample-app/service-administration), next to [app-mailbox](/sample-app/app-mailbox) (the mail client). Vue 3, TypeScript, Vite, Tailwind CSS and the components of [shadcn-vue](https://www.shadcn-vue.com).

| Tab | |
| --- | --- |
| **Databases** | The databases the service is connected to (`source` or `target`; one per environment): size, rows and size per table, sequences. **Seed** fills an empty database with generated data (the profile of the README of the service: users, messages per user, Zipf skew, text and attachment sizes, replies, labels, an optional size limit), **Reset** empties it (type `RESET <alias>`). The seed runs with their progress. |
| **Load runs** | Starts an open-loop load run against the mailbox service (arrival rate, duration, warm-up, mix of the operations, which users, timeouts), shows the runs and, for a run, the failure rate, the latencies of reads and writes (p50, p95, p99, max), the errors by code (`503` is the write freeze), the requests per database (`X-Database`). **The events** of a migration (`schreibstopp`, `lag_null`, `umschalten_start`, …) can be posted by hand; the migration procedure posts them through the API. The files `anfragen.csv` and `ereignisse.csv` are downloads. **Verification** (K3) looks for every acknowledged write of the run in a database. |
| **Consistency** | Compares two databases table by table (rows, checksum, missing and additional keys, violated foreign keys, sequences) and downloads `konsistenz.csv`. It needs a service that is connected to both databases. |

## The API

The types are made from the contract, not written by hand: [`lib-api-contracts`](/sample-app/api-contracts) is the git submodule `contracts/` (like in the other repositories), `npm run generate` turns `administration-api.yaml` into `src/api/schema.d.ts` (openapi-typescript, not committed), and the calls go through a typed client (openapi-fetch). A change of the contract that breaks the page fails the type check.

The browser talks to **one origin**: nginx serves the page and forwards `/api/` to `service-administration.service-administration.svc.cluster.local` (the service of the same cluster; the name is the same in PROTO SOURCE and PROTO TARGET, so the same image runs in both). No CORS, no configuration. The CSV files are plain downloads through the same proxy.

## Build, test, run

```bash
git submodule update --init          # the contracts (needs read access to the private repository)
npm ci
npm test                             # vitest: the formatting, the client, the databases tab against a small service in memory
npm run build                        # types, type check, build into dist/

ADMINISTRATION_URL=http://localhost:8080 npm run dev                                      # a local administration service
ADMINISTRATION_URL=https://administration.proto-source.seschiessl.de npm run dev          # the one in the cluster (over the tailnet)
```

The image (`docker build -t app-administration .` after `npm run build`) is nginx without root (`nginx-unprivileged`, user 10001, port 8080, `/healthz`) and works with a read-only file system.

## CI

[`ci.yml`](.github/workflows/ci.yml): types from the contract, type check, tests, the build of the page and of the image, and a start check of the image with the file system read-only. The contracts submodule is fetched with a token that can read the private contracts repository (secret `CONTRACTS_TOKEN`, also as a Dependabot secret). On a merge to main the image is pushed to the registry as `app-administration:<commit>` and `app-administration:main` (OIDC, the identity is in tf-az-shared). The deployment is in [argocd-proto](/infrastructure/argocd) (`base/app-administration`).

## Limits

* The page shows what the service in its own environment is connected to. A consistency check between the two environments needs one service with both databases (not the case yet).
* No sign-in: the administration service has none either, and it is only reachable in the private network. It can reset a database: do not open it to anybody else.
* The state of the dialogs is not kept over a reload of the page; the runs are kept by the service (in memory, their files on its volume).
