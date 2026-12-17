# app-mailbox

The web page of the mailbox application of the thesis *Unterbrechungsfreie Live-Migration von PostgreSQL-Datenbanken*: a small mail client for the [mailbox service](/sample-app/service-mailbox). Vue 3, TypeScript, Vite, Tailwind CSS and the components of [shadcn-vue](https://www.shadcn-vue.com) (Reka UI).

It is there for the experiments as much as for reading mail: it shows **what a user of the application sees while the database is migrated**.

| In the header | |
| --- | --- |
| `database: source` / `target` | The header `X-Database` of the last answer. It changes when the switch-over happened. |
| `writes open` / `writes paused` | The write freeze of the switch-over (the service refuses writes with `503` and `Retry-After`; reads keep working). The page asks `/ops/status` every 3 seconds. |
| `retry in 3 s` | A write that meets the freeze **waits and is sent again** after `Retry-After` (for up to two minutes), so the user sees a pause, not an error. Only a refused write (`503`) is repeated: it did not happen. A write that got no answer is not repeated, it may have happened. |

What the page does: pick a user (the first page, or any id), the folders with counters, the messages of a folder (newest first, paged, unread only), search, a message with recipients, labels and attachments, mark as unread, star, archive, trash, delete, write a message (stored in *Sent*, it is not delivered), create a user. Opening an unread message marks it as read, which is a write.

## The API

The types are made from the contract, not written by hand: [`lib-api-contracts`](/sample-app/api-contracts) is the git submodule `contracts/` (like in the two Java services), `npm run generate` turns `mailbox-api.yaml` into `src/api/schema.d.ts` (openapi-typescript, not committed), and the calls go through a typed client (openapi-fetch). A change of the contract that breaks the page fails the type check.

The browser talks to **one origin**: nginx serves the page and forwards `/api/` to `mailbox.mailbox.svc.cluster.local` (the service of the same cluster; the name is the same in PROTO SOURCE and PROTO TARGET, so the same image runs in both). There is no CORS and no configuration.

## The components

The controls (button, select, dialog, input, badge, tooltip, toasts, …) are the components of **shadcn-vue**, copied into `src/components/ui/` (style `reka-nova`, `components.json`): they are part of this repository and can be changed. More come with `npx shadcn-vue@latest add <component>`. The page follows the light or dark setting of the system. Fonts are the system fonts, the page loads nothing from third parties.

## Build, test, run

```bash
git submodule update --init          # the contracts (needs read access to the private repository)
npm ci
npm test                             # unit tests (vitest): the retry of a write at the freeze, the store against a small service in memory
npm run build                        # types, type check, build into dist/

MAILBOX_URL=http://localhost:8080 npm run dev                              # a local mailbox service
MAILBOX_URL=https://mailbox.proto-source.seschiessl.de npm run dev         # the one in the cluster (over the tailnet)
```

The image (`docker build -t app-mailbox .` after `npm run build`) is nginx without root (`nginx-unprivileged`, user 10001, port 8080, `/healthz`) and works with a read-only file system; nginx writes to `/tmp`.

## CI

[`ci.yml`](.github/workflows/ci.yml): types from the contract, type check, tests, the build of the page and of the image, and a start check of the image with the file system read-only (page, fallback to `index.html`, `/api/` forwarded). The contracts submodule is fetched with a token that can read the private contracts repository (secret `CONTRACTS_TOKEN`). On a merge to main the image is pushed to the registry as `app-mailbox:<commit>` and `app-mailbox:main` (OIDC, the identity is in tf-az-shared). The deployment is in [argocd-proto](/infrastructure/argocd).

## Limits

* No sign-in: the mailbox service has none either (a user is the id in the path), and it is only reachable in the private network.
* The page does not show the administration functions (seed, load runs, consistency check): they are the API of [service-administration](/sample-app/service-administration).
* A message that is written is stored in the folder *Sent* of the user only, not delivered to the mailbox of the recipient.
