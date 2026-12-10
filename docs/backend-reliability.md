# Backend Reliability Notes

## JWT lifetime

JWT durations are centralized under the `jwt` configuration prefix and validated as positive millisecond values. Access tokens remain 15 minutes. Refresh tokens are explicitly configured for 12 hours, matching the previous hardcoded runtime lifetime; existing issued tokens are not changed.

## Health and readiness

`/health` remains the existing plain `OK` compatibility endpoint. Actuator exposes status-only health responses because details are disabled publicly.

- Liveness: `GET /actuator/health/liveness` checks application liveness state only.
- Readiness: `GET /actuator/health/readiness` aggregates readiness state, PostgreSQL (`db`) and Redis (`redis`).

Configure Render's health check to use `/actuator/health/readiness` after deployment. Keep `/health` available for existing clients that depend on its current response. A readiness failure should remove the instance from service; it is not a liveness failure.

## Order mutation locking

Order status mutations, payment approval/rejection and cancellation acquire the existing pessimistic order lock regardless of task-execution flags. Task execution continues to acquire the same order lock first, preserving the shared lock order. PostgreSQL-backed concurrent behavior still requires database-level verification because database-free tests can verify invocation and transaction boundaries, not row-lock scheduling.
