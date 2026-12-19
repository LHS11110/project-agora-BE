# ORCID login

The `/login` page offers ORCID when `/api/auth/providers` reports `orcid:true`.

Register an ORCID Public API client with application URL `https://frelog.p-e.kr/` and the exact **Redirect URI**:

```text
https://frelog.p-e.kr/api/irade/auth/orcid/callback
```

The path keeps the name under which the client was registered. Spring also serves `https://frelog.p-e.kr/api/auth/orcid/callback`; to move to it, add it to the client at ORCID first, then change `ORCID_REDIRECT_URI`.

## Private credentials

The current server uses `/home/steam/.config/agora/orcid.env` (owner `steam`, mode `0600`; parent directory `0700`). This file is outside Git. Set only the two credential fields, without quotes:

```dotenv
ORCID_OAUTH_ENABLED=false
ORCID_CLIENT_ID=
ORCID_CLIENT_SECRET=
ORCID_ISSUER=https://orcid.org
ORCID_REDIRECT_URI=https://frelog.p-e.kr/api/irade/auth/orcid/callback
```

`ORCID_ENV_FILE` in the backend `.env` selects that file. Compose `env_file` uses `format: raw`, preserving `$`, `#` and other secret characters without interpolation. The Spring `environment` block must not override those values. Docker Compose 2.30+ is required for raw env files. Never print `docker compose config` or container environment dumps: use `config --quiet`.

After entering credentials:

```bash
python3 scripts/activate-orcid.py --check
python3 scripts/activate-orcid.py
```

The helper validates without executing the file, atomically enables OAuth while preserving ownership/mode, and recreates only Spring. Existing C++ and VM connections are retained. Verify Spring health and `GET /api/auth/orcid/status`. No rebuild is needed to change credentials. Register sandbox credentials separately and set `ORCID_ISSUER=https://sandbox.orcid.org` only for testing; sandbox and production identifiers do not share an account identity.

## Database and identity

Apply `project-agora-DB/mssql/migrations/2026-11-13-irade-orcid.sql` followed by `2026-11-13-orcid-account-constraints.sql` with the administrator migration procedure before deploying this Spring version. The second migration updates the legacy authentication and email CHECK constraints to accept verified ORCID-only accounts; adding columns alone is insufficient. The same additive migration is included in initial database setup. Back up and verify the database first.

`users.orcid` and `users.orcid_issuer` have a filtered composite unique index. New researchers have no invented email or local password. Their ORCID identity maps to a normal Agora `user_id`, nickname/tag, role and active status. Existing Agora accounts must authenticate and explicitly start an ORCID linking flow within 10 minutes of that authentication. Matching names/emails never link accounts, and an ORCID already belonging to another account cannot be reassigned. Account erasure removes both identity fields and invalidates old tokens.

ORCID authentication uses the official server's authorization-code flow and `/authenticate` scope. Spring exchanges the code on the server and validates the returned identifier/check digit and scope. ORCID access tokens are not used for other profile operations and are not persisted or returned to the browser. Client secrets stay on the server.

## HTTP API

| Endpoint | Behavior |
| --- | --- |
| `GET /api/auth/orcid/status` | Whether the provider is configured; never returns credentials |
| `GET /api/auth/orcid/start` | Begin login/automatic registration; bind state to HttpOnly browser cookie |
| `POST /api/auth/orcid/link` | Authenticated explicit link to an existing account |
| `GET /api/irade/auth/orcid/callback`, `GET /api/auth/orcid/callback` | Consume expiring DB state once, verify ORCID and create a one-use login handoff |
| `POST /api/auth/orcid/session` | Same-origin, cookie-bound one-use handoff; return login/MFA challenge and ORCID identity |
| `GET /api/auth/orcid/me` | Authenticated researcher profile |

Existing-account password/MFA confirmation is used only for linking. MFA enrollment on an ORCID account is enforced before issuing a usable application token.

OAuth state is stored as hashes in `auth_orcid_attempts`, bound to a separate random browser cookie, expires after 10 minutes and is consumed before the token exchange. A callback replay therefore fails even after an upstream failure. A cookie-bound handoff expires after 60 seconds, is bound to the request IP and can be consumed once from the configured origin. Handoffs are in Spring memory; a restart or multiple replicas without sticky routing requires restarting login. Neither JWTs nor provider access tokens appear in redirects. Edge and inner nginx omit callback query strings from access logs and use `Referrer-Policy: no-referrer`.

## Validation

ORCID client/identity/integration tests cover code exchange serialization, missing scope, ID check digits, private-email registration, repeat login, explicit linking, state/browser mismatch, expired state, replay, handoff origin/one-use checks, suspended/erased identities and existing JWT/MFA/erasure regressions. Browser tests use a provider fixture; they do not claim an actual ORCID user consent flow. Production user authentication must be checked with a real ORCID account after configuring credentials.

References: [ORCID authentication](https://info.orcid.org/documentation/integration-and-api-faq/), [Public API client registration](https://info.orcid.org/ufaqs/how-do-i-register-a-public-api-client/), [sign-in guidelines](https://info.orcid.org/documentation/integration-guide/orcid-oauth-sign-in-guidelines/).

## Return to the app

The callback returns only to `/login?orcid=success`, `/login?orcid=cancelled` or `/login?orcid=failed` on the configured public origin; no return address is accepted from the request.

## Registration constraint regression

The first ORCID rollout added identity columns but did not update `CK_users_Auth` and `CK_users_EmailRequired`. ORCID authentication could succeed while the subsequent user INSERT failed; the rolled-back transaction left no account and the callback displayed the common failure message. Apply the account-constraints migration to fix both rules. The correction is validated against real SQL Server CHECK constraints, not only Hibernate-generated H2 tables. Start a fresh login after a failed attempt because OAuth state and authorization codes are one-use.
