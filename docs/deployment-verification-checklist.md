# Render Deployment Verification Checklist

Manual checklist for the deployed backend. This document does not change
Render, inspect secret values, connect to PostgreSQL, execute SQL, or activate
any scheduling feature.

## 1. Identify the deployed release

- **[Render dashboard]** Open the backend service, record the latest successful
  deploy ID, deploy timestamp, branch, and commit SHA shown by Render.
- **[Local repository]** Compare that SHA with the intended release:
  `git rev-parse HEAD` currently resolves to `7ed080e`; the F2B hardening
  commit is `7593bea`.
- **[Render dashboard]** Confirm the service is running the intended commit,
  not only a successful build from the correct branch. Record the previous
  known-good deploy for rollback.

## 2. Verify environment configuration

**[Render dashboard]** Confirm that the following variable names exist where
the corresponding integration is enabled. Inspect names and presence only;
never copy or display values in tickets, logs, screenshots, or this repository.

- PostgreSQL: `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`
- Authentication: `JWT_SECRET`
- Redis over TLS: `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD`
- Bootstrap administrator: `ADMIN_NAME`, `ADMIN_EMAIL`, `ADMIN_PASSWORD`
- Frontend and OAuth: `FRONTEND_URL`, `GOOGLE_CLIENT_ID`,
  `GOOGLE_CLIENT_SECRET`
- Email: `SPRING_MAIL_USERNAME`, `SPRING_MAIL_PASSWORD`, `BREVO_API_KEY`
- QR and payments: `QR_SECRET`, `RAZORPAY_KEY_ID`, `RAZORPAY_KEY_SECRET`,
  `RAZORPAY_WEBHOOK_SECRET`
- Runtime: `PORT` is optional and defaults to `8080`; Render normally supplies
  the service port.

Do not add ad hoc database, Redis, JWT, or feature-flag values during this
verification. Confirm that `ddl-auto` has not been changed in the deployed
release; the schema baseline is still pending.

## 3. Verify feature flags

**[Render dashboard]** Confirm that no environment override changes these
properties from their checked-in disabled defaults:

```text
kitchen.task-execution.enabled=false
kitchen.task-execution.adaptive-scheduling.enabled=false
kitchen.task-execution.adaptive-estimation.enabled=false
```

If Render exposes relaxed Spring environment names, also check for overrides
such as `KITCHEN_TASK_EXECUTION_ENABLED`,
`KITCHEN_TASK_EXECUTION_ADAPTIVE_SCHEDULING_ENABLED`, and
`KITCHEN_TASK_EXECUTION_ADAPTIVE_ESTIMATION_ENABLED`. Remove or correct an
unexpected override through the normal change-control process; do not enable
the flags as part of this checklist.

## 4. Verify PostgreSQL schema safely

- **[Render dashboard]** Confirm that a current backup/snapshot exists and
  record its timestamp, retention, restoration target/process, and owner.
- **[Manual database operator]** Use the read-only role and the inspection
  queries in `docs/database/schema-safety.md:51` to capture server identity,
  relevant tables/columns, constraints, foreign keys, and indexes.
- **[Manual database operator]** If either adaptive table already exists, run
  the duplicate, orphan, and invalid-value checks in
  `docs/database/schema-safety.md:145` before choosing any migration.
- **[Manual database operator]** Compare the output with the reviewed entity
  contract in `docs/database/schema-safety.md:17`. Do not assume the local
  schema or Hibernate `ddl-auto=update` output matches production.
- Do not execute `V1__task_execution_adaptive_estimation_baseline.sql` during
  this deployment verification. It is guarded preparation only, and the
  production baseline must be established first.

## 5. Verify Redis and health readiness

- **[Render dashboard/browser]** Request `GET /health`; preserve the existing
  plain `OK` compatibility response.
- **[Render dashboard/browser]** Request `GET /actuator/health/liveness` and
  confirm a minimal successful liveness response.
- **[Render dashboard/browser]** Request `GET /actuator/health/readiness` and
  confirm a minimal successful response. This endpoint aggregates application
  readiness, PostgreSQL, and Redis; it must not expose dependency details or
  credentials.
- **[Render dashboard]** If readiness fails, inspect service logs and the
  dependency configuration without printing secrets. Do not treat a Redis or
  PostgreSQL outage as a healthy deployment.
- **[Render dashboard]** Set or confirm the Render health-check path is
  `/actuator/health/readiness` after the endpoint succeeds. Keep `/health`
  available for existing clients.

## 6. Verify origins and WebSocket compatibility

**[Render dashboard/release review]** Confirm the deployed origin policy still
matches the configured patterns:

- `http://localhost:3000`
- `http://localhost:5173`
- `http://localhost:5500`
- `http://127.0.0.1:5500`
- `https://*.ngrok-free.dev`
- `https://*.ngrok-free.app`
- `https://smart-canteen-management-system-scms.onrender.com`

The actual `FRONTEND_URL` value must be checked manually without recording it
here. A new frontend origin requires an explicit backend configuration change.

- **[Render dashboard]** Confirm the service has one instance for the current
  in-memory STOMP broker, or document an approved single-broker/sticky-session
  design before scaling horizontally. Cross-instance WebSocket broadcasts are
  not established by the current contract.
- **[Frontend/manual browser]** From an approved origin, connect to
  `/ws-orders` using SockJS/STOMP and send `Authorization: Bearer <accessToken>`
  in the STOMP `CONNECT` frame. Subscribe only to role-authorized destinations.
- Confirm reconnect behavior obtains fresh REST snapshots because WebSocket
  messages are broadcasts without replay or cursors. See
  `docs/backend-integration-guide.md:223` and
  `docs/backend-integration-guide.md:258`.

## 7. Safe sequence for the hardening deploy

1. **[Render dashboard]** Record the current deploy, rollback target, health
   status, instance count, environment-variable presence, and backup status.
2. **[Render dashboard]** Deploy the commit containing F2B hardening
   (`7593bea`), or the current descendant `7ed080e` if the release includes the
   documentation commit. Keep all scheduling flags disabled.
3. **[Render dashboard]** Wait for build/startup completion and inspect logs for
   configuration binding, database startup, Redis startup, and health failures.
   Do not disclose token, password, connection-string, or exception-secret
   values.
4. **[Browser/HTTP client]** Verify `/health`, liveness, readiness, and the
   existing authentication/API smoke path. Verify that readiness remains
   minimal and that Redis/PostgreSQL failures are not reported as ready.
5. **[Render dashboard]** Confirm the Render health-check path is readiness,
   the instance count remains WebSocket-compatible, and the service is serving
   the intended commit.
6. **[Frontend/manual browser]** Verify one authenticated WebSocket connection,
   authorized subscriptions, and snapshot recovery after reconnect.
7. Do not enable task execution, adaptive scheduling, or adaptive estimation.
   Schema migration and feature activation remain separate change-controlled
   activities.

## 8. Rollback decision

- If the hardening release cannot start or fails its readiness check because of
  an application regression, **[Render dashboard]** redeploy the recorded
  previous known-good commit (`e749f52` or the actual prior production SHA)
  and recheck `/health` and readiness.
- If readiness fails because PostgreSQL or Redis is unavailable, first follow
  the infrastructure incident path; do not enable flags or change schema
  settings to mask the dependency failure.
- The F2B hardening changes do not authorize schema migration. Preserve the
  backup and use the documented database rollback/recovery procedure in
  `docs/database/schema-safety.md:235` for any later schema operation.

## Manual-access summary

The following require Render dashboard or approved operator access: deployed
commit identification, deploy/rollback selection, environment-variable
presence, feature-flag overrides, backup verification, instance count, Render
health-check path, logs, and dependency incident status. PostgreSQL inspection
requires a separate read-only database operator; no database connection is
performed by this checklist.
