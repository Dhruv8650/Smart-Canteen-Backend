# Backend Integration Guide

Practical contract reference for the frontend kitchen, order-status, scheduling, ETA, and WebSocket integration. This guide lists implemented surfaces only; it does not define new API behavior.

## Base URL and authentication

Use the deployed backend origin as `${BACKEND_ORIGIN}`. REST requests use a stateless JWT:

```http
Authorization: Bearer <accessToken>
```

The access-token lifetime is configured as 15 minutes and the refresh-token lifetime as 7 days. Roles are `USER`, `ADMIN`, `MANAGER`, and `KITCHEN`; Spring role checks use these names without the `ROLE_` prefix in requests.

### Login

`POST /users/login` is public.

```json
{
  "email": "kitchen@example.com",
  "password": "secret"
}
```

```json
{
  "success": true,
  "message": "Login successful",
  "data": {
    "accessToken": "<jwt>",
    "refreshToken": "<refresh-jwt>",
    "user": {
      "id": 42,
      "name": "Kitchen User",
      "email": "kitchen@example.com",
      "role": "KITCHEN",
      "active": false
    }
  }
}
```

`active` is part of the response DTO but should not be used for authorization; the current response constructor does not populate it from the persisted user. Use the `role` and successful authentication instead.

`POST /users/refresh` is public and accepts:

```json
{ "refreshToken": "<refresh-jwt>" }
```

The success response is a plain object, not an `ApiResponse` envelope:

```json
{ "accessToken": "<new-access-jwt>" }
```

`GET /users/me` requires authentication and returns the current user in an `ApiResponse` envelope.

## REST contract

The following endpoints are the integration surface relevant to kitchen scheduling and ETA. All successful JSON responses except the explicitly noted cases use:

```json
{ "success": true, "message": "...", "data": ... }
```

| Method and path | Required role | Purpose |
| --- | --- | --- |
| `GET /menu` | Public | Paginated menu. Supports `page`, `size`, `sortBy`, `direction`, `foodCategory`, `available`, and `search`. |
| `GET /canteen` | Public | Current canteen status and readiness flags. |
| `POST /orders` | `USER` | Places an order. |
| `GET /orders/my-orders` | `USER` | Lists the authenticated user’s orders. |
| `GET /orders/{orderId}` | Authenticated | Fetches one order; the controller has no additional role annotation. |
| `GET /kitchen/orders` | `KITCHEN` | Kitchen queue sorted by calculated priority, with queue and ETA fields populated. |
| `GET /kitchen/schedule` | `KITCHEN` | Resource schedule snapshot. |
| `PATCH /kitchen/orders/{orderId}/status?status={OrderStatus}` | `KITCHEN` | Updates an order status. The status is a query parameter, not a JSON body. |
| `POST /kitchen/orders/{orderId}/items/{orderItemId}/executions` | `KITCHEN` plus task execution flag | Dispatches or retrieves the current task execution. Optional `previousExecutionId` supports redispatch after abandonment. |
| `POST /kitchen/orders/{orderId}/items/{orderItemId}/executions/{executionId}/start` | `KITCHEN` plus task execution flag | Moves a dispatched execution to `IN_PROGRESS`. |
| `POST /kitchen/orders/{orderId}/items/{orderItemId}/executions/{executionId}/complete` | `KITCHEN` plus task execution flag | Completes an in-progress execution and records actual duration. |
| `POST /kitchen/orders/{orderId}/items/{orderItemId}/executions/{executionId}/abandon` | `KITCHEN` plus task execution flag | Abandons a dispatched or in-progress execution. |
| `POST /kitchen/canteen/kitchen-ready` | `KITCHEN` | Marks the kitchen ready. Returns plain text `Kitchen is ready`. |

The controller also exposes customer/admin order, invoice, reorder, cancellation, and manager pickup-verification endpoints. They are outside the kitchen scheduling handover and should be integrated from their respective controller contracts rather than inferred here.

### Placing an order

`POST /orders` accepts `OrderRequestDTO`:

```json
{
  "items": [
    { "foodItemId": 17, "quantity": 2 }
  ],
  "paymentMethod": "UPI",
  "fulfillmentType": "DINE_IN"
}
```

`paymentMethod` is required and is one of `CASH`, `UPI`, or `CARD`. `fulfillmentType` is `DINE_IN` or `TAKEAWAY`; the DTO default is `DINE_IN`.

### Kitchen queue and dynamic ETA

`GET /kitchen/orders` returns an array of `OrderResponseDTO` objects inside `data`. The scheduling-related fields are:

```json
{
  "id": 101,
  "status": "PREPARING",
  "priorityScore": 2.75,
  "queuePosition": 1,
  "estimatedReadyAt": "2026-12-10T10:35:00",
  "resourceAwareEstimatedReadyAt": "2026-12-10T10:38:00"
}
```

This is a response fragment; the actual DTO also contains user, items, amount, status-label, display, pickup, and timing fields. `estimatedReadyAt` is the existing cumulative preparation estimate. `resourceAwareEstimatedReadyAt` is the resource-timeline estimate. `priorityScore` and `queuePosition` are calculated for the kitchen queue. These fields may be `null` on ordinary order responses such as `GET /orders/my-orders`, because the base order mapper does not populate the kitchen queue calculation there.

Forecasts are nullable. A `null` forecast means no forecast was produced for that response; it is not a zero-duration or zero-error forecast. Frontend code must render a not-available state and must not parse `null` as a timestamp.

### Schedule snapshot

`GET /kitchen/schedule` returns:

```json
{
  "success": true,
  "message": "Kitchen schedule fetched",
  "data": {
    "scheduledAt": "2026-12-10T10:30:00",
    "totalOrders": 2,
    "totalTasks": 3,
    "bottleneck": {
      "resource": "GRILL",
      "workloadMinutes": 18,
      "congestion": 0.6,
      "pressure": 0.6
    },
    "resources": [
      {
        "resource": "GRILL",
        "workloadMinutes": 18,
        "congestion": 0.6,
        "pressure": 0.6,
        "availableAt": "2026-12-10T10:48:00",
        "totalDurationMinutes": 18,
        "dispatchQueue": [
          {
            "orderId": 101,
            "orderItemId": 501,
            "foodItemId": 17,
            "durationMinutes": 8,
            "sequence": 1,
            "execution": {
              "id": 701,
              "status": "DISPATCHED",
              "resource": "GRILL"
            }
          }
        ],
        "timeline": [
          {
            "orderId": 101,
            "orderItemId": 501,
            "foodItemId": 17,
            "durationMinutes": 8,
            "sequence": 1,
            "startTime": "2026-12-10T10:30:00",
            "endTime": "2026-12-10T10:38:00"
          }
        ]
      }
    ],
    "orderReadyTimes": [
      { "orderId": 101, "readyAt": "2026-12-10T10:38:00" }
    ]
  }
}
```

The backend returns one resource entry for each `KitchenResourceType`: `GRILL`, `FRYER`, `BEVERAGE`, and `PREPARATION`. Empty queues and timelines are represented by empty arrays. `bottleneck` can be `null` when no bottleneck is available. Schedule `LocalDateTime` values are serialized without a zone suffix; the backend calculates them in UTC.

## Task execution lifecycle

Task identity is the tuple `orderId`, `orderItemId`, and the current `execution.id`. The `scheduleGeneration` increases when an abandoned execution is redispatched.

1. **Dispatch:** `POST /kitchen/orders/101/items/501/executions`. With no `previousExecutionId`, the first dispatch creates a `DISPATCHED` execution. If one already exists, the endpoint returns the existing first execution instead of creating a duplicate; the status is `200` and the message is `Existing task execution returned`. A newly created execution returns `201` and `Task dispatched`.
2. **Start:** `POST .../executions/701/start`. Only `DISPATCHED` can transition to `IN_PROGRESS`, and the order must be `PREPARING`.
3. **Complete:** `POST .../executions/701/complete`. Only `IN_PROGRESS` can transition to `COMPLETED`. `actualDurationSeconds` is then populated and adaptive feedback may be applied when enabled.
4. **Abandon:** `POST .../executions/701/abandon`. A `DISPATCHED` or `IN_PROGRESS` execution can become `ABANDONED` while the order is `PENDING` or `PREPARING`.
5. **Redispatch:** Repeat dispatch with `?previousExecutionId=701`. The previous execution must be `ABANDONED`; the backend creates the next generation. If another client already created the successor, the existing successor is returned.

The lifecycle response shape is:

```json
{
  "success": true,
  "message": "Task execution updated",
  "data": {
    "id": 701,
    "orderId": 101,
    "orderItemId": 501,
    "foodItemId": 17,
    "resource": "GRILL",
    "quantity": 2,
    "scheduleGeneration": 1,
    "predictedDurationSeconds": 480,
    "status": "IN_PROGRESS",
    "dispatchedAt": "2026-12-10T10:30:00Z",
    "startedAt": "2026-12-10T10:31:00Z",
    "completedAt": null,
    "actualDurationSeconds": null,
    "abandonedAt": null,
    "updatedAt": "2026-12-10T10:31:00Z"
  }
}
```

The backend accepts repeated transition requests for the current status and returns the current execution. A stale or superseded execution ID returns `409`. There is no separate GET execution endpoint; use the schedule’s optional execution summary or retain the lifecycle response.

When an order leaves preparation for `CANCELLED`, `PACKING`, or `READY`, open executions are abandoned by the backend. Treat the next schedule/queue snapshot as authoritative.

## WebSocket/STOMP contract

### Connection and authentication

- SockJS/STOMP endpoint: `${BACKEND_ORIGIN}/ws-orders`.
- The HTTP endpoint is permitted by the servlet security rules, but the STOMP `CONNECT` frame must include the native header `Authorization: Bearer <accessToken>`.
- The interceptor validates the token and stores the authenticated user in the WebSocket session.
- `SUBSCRIBE` is authorized per destination. A missing/expired token or invalid identity rejects the connection/subscription.
- The server exposes `/topic` as the broker prefix and `/app` as the application prefix. There are no implemented client command handlers; do not send commands to `/topic`, and use REST for task mutations.

Example STOMP client setup:

```javascript
const socket = new SockJS(`${BACKEND_ORIGIN}/ws-orders`);
const client = Stomp.over(socket);
client.connect(
  { Authorization: `Bearer ${accessToken}` },
  onConnected,
  onError
);
```

### Subscriptions and payloads

| Destination | Required role | Payload published by the backend |
| --- | --- | --- |
| `/topic/kitchen/orders` | `KITCHEN` | Raw JSON array of `OrderResponseDTO` objects; not wrapped in `ApiResponse`. |
| `/topic/kitchen/schedule` | `KITCHEN` | Raw `KitchenScheduleSnapshotResponseDTO`; not wrapped in `ApiResponse`. |
| `/topic/admin/orders` | `ADMIN` | Raw `OrderResponseDTO`. |
| `/topic/user/{userId}` | Authenticated user whose ID equals `{userId}` | Raw `OrderResponseDTO`. |
| `/topic/canteen/status` | Any authenticated user | Raw `Canteen` entity shape: `id`, `status`, `closingSoonUntil`, `kitchenReady`, `managerReady`. |
| `/topic/orders` | `ADMIN`, `MANAGER`, or `KITCHEN` | Legacy destination is authorized, but the current publisher does not send the normal order events there. Do not depend on it. |

Order creation and order-status events publish user/admin updates. When execution-aware scheduling is enabled, task execution changes request a coalesced refresh that publishes both the kitchen queue and schedule. When execution-aware scheduling is disabled, task lifecycle changes do not independently trigger that schedule refresh; order events still publish the normal queue/schedule path.

WebSocket messages are event broadcasts, not a replay log. There is no cursor, event ID, or replay endpoint in the current contract.

## Errors and replay behavior

Typical REST error shapes are:

```json
{ "error": "Unauthorized" }
```

for `401`, and:

```json
{ "error": "Forbidden" }
```

for `403`. Application errors normally use:

```json
{
  "timestamp": "2026-12-10T10:31:00",
  "status": 409,
  "error": "Conflict",
  "message": "Only an in-progress execution can be completed",
  "path": "/kitchen/orders/101/items/501/executions/701/complete"
}
```

Important cases:

- `401`: missing, invalid, expired, or blacklisted bearer token. Refresh or re-authenticate; the blacklist path may return a plain text message.
- `403`: authenticated user lacks the required role or WebSocket destination ownership.
- `404`: resource not found, or task execution is disabled (`Task execution is unavailable`).
- `400`: invalid enum/query parameter, non-positive path ID, or invalid execution action.
- `409`: illegal lifecycle transition, stale/superseded execution, order no longer active/preparing, or clock/order conflict.
- `5xx`: backend failure; do not infer task state from a failed mutation.

On WebSocket reconnect, first obtain a fresh REST snapshot (`GET /kitchen/orders` and `GET /kitchen/schedule` for kitchen screens, or `GET /orders/my-orders`/`GET /orders/{id}` for customer screens), then reconnect and resubscribe. REST snapshots are the recovery mechanism because missed WebSocket messages are not replayed.

## Frontend integration requirements

- Preserve nullable ETA values and show an explicit unavailable state.
- Distinguish the REST `ApiResponse` envelope from raw WebSocket payloads.
- Use `orderItemId` for the task row and `execution.id` plus `scheduleGeneration` for the current execution attempt.
- Use the exact uppercase enum values for `OrderStatus`, `TaskExecutionStatus`, and `KitchenResourceType`.
- Send task mutations as POST requests with action in the path; no request body is defined.
- Use the `status` query parameter for kitchen order-status updates; do not send `UpdateOrderStatusDTO` to that endpoint.
- Treat `201` and `200` as valid dispatch responses and use the returned execution as authoritative.
- Refresh on `409` before retrying a mutation; do not retry a stale execution blindly.
- Use ISO-8601 parsing. `Instant` task timestamps include `Z`; schedule/order `LocalDateTime` values do not include an offset but represent backend UTC time.
- Do not assume WebSocket delivery ordering across topics. Reconcile with the newest REST snapshot after reconnect or a detected inconsistency.
- Do not publish broker messages from the client; all current state changes are REST operations.

## Feature flags and backward compatibility

The checked-in defaults are all `false`:

| Property | Dependency and frontend impact |
| --- | --- |
| `kitchen.task-execution.enabled` | Master switch. When `false`, task dispatch/start/complete/abandon endpoints return `404`; existing kitchen queue and schedule endpoints remain available. |
| `kitchen.task-execution.adaptive-scheduling.enabled` | Effective only when task execution is enabled. When `true`, execution-aware remaining work is included in scheduling and task changes trigger coalesced queue/schedule WebSocket refreshes. |
| `kitchen.task-execution.adaptive-estimation.enabled` | Effective only when task execution is enabled. It enables completion feedback; for the full adaptive resource-aware path, enable it together with adaptive scheduling. |
| `kitchen.task-execution.adaptive-estimation.learning-rate` | Default `0.25`; backend tuning only, not a frontend setting. |
| `kitchen.task-execution.adaptive-estimation.max-error-seconds` | Default `300`; backend tuning only. |
| `kitchen.task-execution.adaptive-estimation.min-estimate-seconds` / `max-estimate-seconds` | Defaults `1` / `7200`; backend bounds only. |

With task execution enabled but adaptive scheduling disabled, the HTTP schedule can enrich dispatch-queue entries with an optional `{id,status,resource}` execution summary. With adaptive scheduling enabled, the schedule is built from execution-aware context and WebSocket refreshes are coordinated after task changes. The legacy `estimatedReadyAt` field remains populated in the kitchen queue; `resourceAwareEstimatedReadyAt` is an additional nullable field.

## Recommended integration sequence

1. Implement login, bearer-token storage, refresh, logout, and role-aware routing.
2. Implement kitchen bootstrap with `GET /canteen`, `GET /menu` if needed, `GET /kitchen/orders`, and `GET /kitchen/schedule`.
3. Render both ETA fields separately and handle `null` without fallback-to-zero behavior.
4. Add task dispatch and lifecycle controls using the IDs from the schedule/queue; gate them on the task-execution flag.
5. Connect STOMP with the JWT in the `CONNECT` native header and subscribe only to destinations allowed for the current role.
6. On each message, replace the corresponding raw snapshot; after reconnect, refetch REST snapshots before accepting live updates.
7. Add conflict/error recovery and only then expose adaptive scheduling-specific UI indicators.

## Backend deployment prerequisites

The current `application.properties` references the following deployment configuration:

- PostgreSQL: `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`.
- JWT: `JWT_SECRET`.
- Redis over TLS: `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD`.
- Bootstrap admin: `ADMIN_NAME`, `ADMIN_EMAIL`, `ADMIN_PASSWORD`.
- Frontend/OAuth/email/payment/QR integrations as enabled: `FRONTEND_URL`, `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`, `SPRING_MAIL_USERNAME`, `SPRING_MAIL_PASSWORD`, `BREVO_API_KEY`, `QR_SECRET`, `RAZORPAY_KEY_ID`, `RAZORPAY_KEY_SECRET`, and `RAZORPAY_WEBHOOK_SECRET`.
- `PORT` is optional and defaults to `8080`; the server binds to `0.0.0.0`.
- The reverse proxy must forward the `/ws-orders` SockJS/STOMP routes and support WebSocket upgrade where applicable.
- HTTP CORS currently allows the configured local origins, the listed ngrok patterns, and the deployed Render frontend origin. A different frontend origin requires backend CORS configuration support.
- Backend and frontend should agree that schedule/order `LocalDateTime` values are interpreted as UTC. PostgreSQL and Redis must be reachable before the application starts.

## Integration limitations

There is no current REST endpoint to query execution history independently, no WebSocket replay/cursor contract, and no frontend-specific DTO versioning envelope. The task execution and adaptive scheduling paths are disabled by default. The ordinary order DTO can contain `null` kitchen ETA fields outside the kitchen queue calculation, and WebSocket payloads are raw DTOs rather than `ApiResponse` envelopes. 

