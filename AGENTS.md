# AGENTS.md

## Project Structure

Monorepo: `backend/` (Spring Boot) + `frontend/` (Next.js) + Docker Compose orchestration.

### Backend (`backend/`)

- **Stack**: Java 21, Spring Boot 4.1.3, Gradle, JPA/Hibernate, PostgreSQL, Flyway, Lombok
- **API base**: `/api/v1/` — controllers in `src/main/java/com/arielsoto/spendtracker/`
- **DB migrations**: `src/main/resources/db/migration/` (Flyway, V1/V2 pattern)
- **DDL mode**: `validate` — never auto-modify schema; use Flyway migrations
- **Auth**: OAuth2 (Google/GitHub) via Spring Security; CSRF via XSRF-TOKEN cookie
- **Profiles**: `dev` (verbose logging, session cookie not secure), `prod` (HTTPS forwarding)
- **Runs on**: port 8080

### Frontend (`frontend/`)

- **Stack**: Next.js 16, React 19, TypeScript 5, Tailwind CSS 4, pnpm
- **Package manager**: `pnpm` (NOT npm) — uses `pnpm-lock.yaml`
- **API calls**: `src/app/lib/api.ts` — handles CSRF token injection and credentials
- **OAuth flow**: redirects to backend `/oauth2/authorization/{provider}`
- **Runs on**: port 3000

### Dev Environment

```bash
# Start full stack (Postgres + backend + frontend)
docker compose -f docker-compose.yml -f docker-compose.dev.yml up --build

# Backend only (requires Postgres running separately or via compose)
cd backend && ./gradlew bootRun

# Frontend only
cd frontend && pnpm dev
```

### Useful Commands

```bash
# Backend: run tests (--no-daemon required, see Slice 14)
cd backend && ./gradlew test --no-daemon
# Integration tests (`*IT`, `SpendtrackerApplicationTests`) start Postgres with Testcontainers and need
# Docker. In WSL 2, enable Docker Desktop > Settings > Resources > WSL integration. Without Docker they
# are skipped, not failed.

# Backend: build jar
cd backend && ./gradlew bootJar

# Frontend: lint
cd frontend && pnpm lint

# Frontend: build
cd frontend && pnpm build
```

## Key Conventions

- Backend entities use UUIDs as primary keys
- Spend creates use multipart form: `data` (JSON) + optional `receipt` (file)
- Frontend uses `@/*` path alias mapping to `./src/*`
- Frontend Next.js config: `output: "standalone"` for Docker deployments
- Session cookies: secure in prod, non-secure in dev
- CORS origins must be set via env var `CORS_ALLOWED_ORIGINS`
- SQS queue naming (`<env>-receipt-extraction`, `<env>-spend-enrichment`, plus `-dlq`), queue URL env vars and SQS IAM permissions: `docs/sqs-provisioning.md` (created by hand in the AWS console)
- AWS credentials: every client uses the SDK default credentials chain, never explicit keys. Prod uses the EC2 instance role, dev the `dev-spendtracker` user's key in `.env`. IAM roles, users and policies per environment: `docs/aws-iam.md`
- Prod settings come from Parameter Store under `/spendtracker/prod/` (`database/password`, ...), created by hand and mapped to Spring properties in `application-prod.yml`: a new prod setting needs both. The prod `.env` keeps only `SPRING_PROFILES_ACTIVE`, `AWS_REGION` and the image names, passed to the backend through `env_file` alone (a `NAME: ${NAME}` entry under `environment:` would hide a parameter behind an empty value). Parameters, changing one, first setup: `docs/deploy.md`
- Production nginx (TLS, per-IP rate limits, body size) is edited by hand on the EC2 host; reference copy, limits and how to reload: `docs/nginx.md`. Its receipt upload `client_max_body_size` must match the backend multipart limit
- Production observability (CloudWatch Logs via the Docker `awslogs` driver, SNS alerts topic, DLQ alarms), created by hand in the AWS console: `docs/observability.md`. The log groups must exist before deploying, or the containers fail to start
- Production RDS is private; connecting a client (DBeaver) through the EC2 instance via SSM port forwarding or an SSH tunnel, and the security group rules: `docs/production-database-access.md`
- Login is limited to the emails in the `allowed_emails` table (managed by hand with SQL), toggled by `ACCESS_ALLOWLIST_ENABLED` (on by default, off in `dev`): `docs/access-allowlist.md`
- OAuth apps (Google, GitHub) are registered by hand in each provider's console; GitHub needs one OAuth App per environment, since it accepts a single callback URL: `docs/oauth-apps.md`
- Each deploy runs the images of one commit: the deploy job records its SHA in `deploy.env` on the host, `IMAGE_TAG` is never in `.env`, and a rollback reruns `docker.yml` with a previous SHA. Manual `docker compose` commands on the host go through `scripts/spendtracker-compose.sh` in the `server` repo: `docs/deploy.md`
- `main` is protected by a ruleset (created by hand in GitHub) that requires a pull request and the CI checks in `.github/workflows/ci.yml`; `docker.yml` runs the same checks before every deploy. Renaming a CI job breaks the ruleset: `docs/branch-protection.md`
- Dependabot opens monthly update pull requests (`.github/dependabot.yml`); merging one is a dependency change and needs approval. Dependabot alerts, secret scanning and push protection are repo settings turned on by hand (Settings > Code security)
- Required env vars: `POSTGRES_USER`, `POSTGRES_PASSWORD`, `POSTGRES_DB`, `OAUTH2_*` keys

## Coding Principles

### Simplicity & Readability

- Prefer simple, readable code over clever or dense implementations
- Avoid unnecessary abstractions — only introduce them when there's a clear, repeated need
- Prefer changes with fewer moving parts — smaller, focused changes over sweeping refactors
- Keep functions and methods short and focused on a single responsibility
- Prefer explicit code over implicit — clarity over brevity

### Dependencies

- Do not add, remove, or upgrade dependencies without explicit user approval
- Always explain why a new dependency is needed before introducing it
- Prefer built-in language/framework features over external libraries when possible
- When adding a dependency, consider: maintenance status, security history, bundle size impact
- Document any non-obvious dependency choices in commit messages or code comments

## Agent skills

### Issue tracker

Issues are tracked as GitHub Issues in `arielestebansoto/spendtracker` via the `gh` CLI. See `docs/agents/issue-tracker.md`.

### Triage labels

Default canonical labels: `needs-triage`, `needs-info`, `ready-for-agent`, `ready-for-human`, `wontfix`. See `docs/agents/triage-labels.md`.

### Domain docs

Single-context layout: `GLOSSARY.md` + `docs/adr/` at the repo root. See `docs/agents/domain.md`.
