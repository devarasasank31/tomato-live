# Progress log

Living record of verified engineering progress. Updated after each independently meaningful task.
Commands listed here were actually executed; outcomes are recorded as observed.

## Current phase

**Phase 6 — simulator/load eval, CI, deployment preparation, full documentation set.**
Phases 1, 2, 3, 4 and 5 are complete and verified.

## Environment notes (local machine)

- Java 21 (`JAVA_HOME=C:\Program Files\Java\jdk-21`), Maven 3.9.16 at `C:\tools\apache-maven-3.9.16`.
- The machine's `MAVEN_OPTS` is set to `-DskipTests=true -Dmaven.test.skip=true`, which silently
  disables all tests. Test commands override it: `$env:MAVEN_OPTS='-Xmx1024m'`.
- Docker Desktop must be running for integration tests. Docker engine 29 rejects docker-java's
  legacy API probe (1.32), so `backend/src/test/resources/docker-java.properties` pins
  `api.version=1.44` (project-scoped; no global changes).
- Testcontainers containers are started once per test JVM by `IntegrationTest` (not per class):
  per-class lifecycle restarted containers between classes while Spring reused the cached context
  pointing at the dead port.
- Local dev stack: `docker compose up -d postgres redis` (data volume reset once when V1 was
  corrected to `eta_distance_meters BIGINT`).

## Repository audit (initial)

- Working directory contained many unrelated projects; no existing Tomato Live implementation.
- `https://github.com/devarasasank31/tomato-live.git` reachable but **empty** (no refs).
- A fresh repository was initialized at `tomato-live/` with `origin` set to the required URL.

## Completed tasks

### Phase 1 — foundation, database, Docker, authentication
- Repository skeleton, Docker Compose (postgres/redis/backend/frontend), backend Dockerfile,
  `.env.example`, README, `.gitattributes`.
- Spring Boot 3.5.4 build (Java 21): Web, Security, Data JPA, Data Redis, Validation, Actuator,
  Flyway, jjwt, springdoc, Lombok-free explicit code, Testcontainers.
- Flyway V1 schema (users, actors, orders, order_items, order_events, idempotency_records,
  payments, webhook_events, admin_audit).
- JWT authentication (HS256, BCrypt-12), role-based authorization, consistent error envelope,
  CORS, OpenAPI with bearer scheme.
- Admin actor provisioning (restaurants, riders) + actor listing.
- Tests: 17 (JWT unit + auth/admin integration on real PostgreSQL + Redis).

### Phase 2 — orders, state machine, idempotency, payments
- Menu items (V2) + restaurant catalogue/menu endpoints.
- Order creation: server-side pricing from menu, delivery fee, ownership-scoped reads,
  role-scoped lists, `Idempotency-Key` support (same key + same payload returns the original
  order; different payload → 409; concurrent duplicates resolved through primary-key conflict).
- Order state machine: PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED with explicit
  cancellation rules, 409 on illegal transitions, role guards, payment-required-before-acceptance,
  pessimistic row locking on transitions, event history.
- Payment webhook: HMAC-SHA256 over `t + "." + raw body`, constant-time comparison, timestamp
  tolerance, event-id replay ledger, idempotent processing, amount verification, unknown-order
  rejection (404), unknown event types acknowledged without side effects.
- Real defects found and fixed by these tests:
  1. `save()` on assigned-ID entities performed MERGE, so a replayed webhook silently merged
     instead of violating the primary key — fixed with `Persistable` (insert semantics).
  2. Idempotent replay view was built outside a transaction → `LazyInitializationException` (500).
  3. V1 declared `eta_distance_meters INTEGER` while the entity maps `Long`.
- Tests: 41 total, all passing (`mvn test`, real PostgreSQL + Redis containers).

### Phase 3 — rider location, Redis GEO, offline detection
- `POST /api/riders/:id/location`: rider may ping only for itself (admins may simulate for any
  rider), coordinate range validation, 401 without a token.
- Redis structures (documented in `RiderRedisKeys`): `tomato:rider:geo` (GEO set) and
  `tomato:rider:presence:<id>` (`lat,lng,epochMillis`, TTL = `offline-after-seconds`).
- PostgreSQL writes throttled to one per 15 s per rider via a single conditional `UPDATE`
  (concurrent pings cannot both pass the check); Redis always holds the newest position.
- Offline detection: presence key TTL plus an explicit age check on the stored timestamp, so a
  lingering key still reads as offline; `POST /api/riders/:id/offline` drops presence
  immediately; a scheduled sweep mirrors staleness into the `riders.status` column.
- Nearest-rider search (`GET /api/riders/nearby`, ADMIN only): Redis GEO radius with ascending
  sort + candidate limit, filtered by fresh presence and spare capacity; radius bounded by
  config (5000 m max) and rejected with 400 otherwise.
- Verified Spring Data Redis semantics by decompiling the jars in the local Maven repo
  (no fabricated assumptions): `Metrics.METERS` does not exist, so the query uses
  `RedisGeoCommands.DistanceUnit.METERS`, distances are read from `getValue()` (meters) and
  `includeCoordinates()`/`includeDistance()` are requested explicitly.
- Tests: 16 new (ingestion, ownership, throttle, offline TTL/age/manual/sweep, GEO ordering,
  offline + at-capacity exclusion, radius bound, role guards). Suite total: **57 passing**.

### Phase 4 — transactional outbox, Redis Streams dispatch, rider offers
- V3 schema: `dispatch_outbox` (partial due-index), `rider_offers` (CHECK-constrained
  statuses, partial unique index enforcing one PENDING offer per order), `dispatch_dead_letters`
  (VARCHAR(4000) payload so unparseable records survive storage).
- Order-transition hooks in the same transaction as the state change: READY appends the
  dispatch outbox event, CANCELLED closes live offers, DELIVERED/CANCELLED with an assigned
  rider releases capacity under the rider lock. Lock ordering everywhere: order → offer → rider.
- `OutboxRelay` publishes due rows to Redis Stream `tomato:dispatch:events`
  (publish-then-mark, at-least-once, trimmed to 10k); `DispatchWorker` consumes through a
  consumer group (ack only on success, stalled records reclaimed by `reapOnce` after the retry
  backoff, dead-lettered past `max-delivery-attempts` and acked so they cannot block the group).
- `DispatchService.dispatchReadyOrder` is idempotent under the order row lock: stale-status
  check → existing PENDING offer check → round-limit check → Redis GEO nearest-candidate
  search → offer insert. Capacity-exhausted candidates are skipped and the round is rescheduled
  with `available_at = now + no-rider-retry-ms`; `no-rider-max-attempts` exhaustion emits a
  `DISPATCH_FAILED` order event.
- Offer lifecycle: 30 s TTL, `OfferExpirySweep` expires stale PENDING offers with a conditional
  UPDATE (cannot overwrite a concurrent acceptance) and re-dispatches carrying the offer's
  round number; rider rejection re-dispatches immediately; order cancellation closes offers.
- API: `GET /api/riders/{id}/offers` (self or admin), `POST /api/dispatch/offers/{id}/accept|reject`
  (rider only; accept serializes under the order lock, verifies pending + unexpired, enforces
  rider capacity, assigns `assigned_rider_id`, increments load, records `RIDER_ASSIGNED`).
- Real defect found by the tests: `spring.data.redis.timeout` (2 s) equaled the worker's
  blocking `XREADGROUP BLOCK 2000`, so the client timed out on its own reply and every
  scheduled read failed with "Redis command timed out". Raised the command timeout to 5 s
  with a comment explaining the constraint.
- Test defects fixed: JSONB re-serializes payloads as `{"attempt": 1}` (string containment
  on raw payload text never matched — parse the JSON instead); a double `row()` fetch lost a
  load increment (second fetch returns a fresh entity); manual-offer tests pin their rider
  outside the dispatch radius so the background worker cannot race the partial unique index.
- Tests: 16 new (outbox→relay→stream→worker E2E, duplicate-delivery idempotency, concurrent
  accept with exactly one 200 + one 409, capacity at answer and dispatch time, expiry sweep,
  rejection re-dispatch, cancellation cleanup, poison-event DLQ via the XCLAIM redelivery path,
  inbox permissions, role guards). Suite total: **73 passing**.

### Phase 5 — ETA engine, SSE tracking, AI support, operations dashboard
- **ETA (C1)**: `EtaService` computes delivery ETA from live geometry — rider → restaurant
  haversine distance (Redis GEO coordinates, falling back to the stored rider row) plus
  restaurant → destination distance, at a configurable urban speed, written back onto the order
  (`eta_seconds`, `eta_distance_meters`) and re-computed on every rider ping, assignment and
  state transition. Tests: 11 new (unit geometry + integration refresh paths). Suite: 84 passing.
- **SSE tracking (C2)**: `GET /api/orders/{id}/track` — `SseEmitter` stream with the same
  visibility-checked snapshot read as `GET /api/orders/{id}`, then live `snapshot`/`status`/
  `assigned`/`rider` frames plus a 15 s comment heartbeat so intermediaries do not idle the
  connection. Events published `AFTER_COMMIT` through `OrderTrackingHub` (order status changes,
  dispatch assignment, rider location pings), fan-out to subscribers per order.
  Real defect found by the tracking test: `refreshOnPing` ran inside an
  `AFTER_COMMIT` listener whose transactional resources were still bound, so its ETA write never
  flushed — fixed with `REQUIRES_NEW`. Tests: 4 integration. Suite: 88 passing.
- **AI support + admin stats (C3)**: `POST /api/support/conversations` grounded assistant —
  tool-calling loop over real domain reads (order status/timeline, rider position, ETA), answers
  cite the tool results, no free-form fabrication; conversation persistence scoped to the
  owning customer. `GET /api/admin/stats` (ADMIN): orders by status, pending offers,
  unpublished outbox rows, dead letters, riders online/total — the numbers the dashboard shows.
  Tests: 16 new (service unit + integration, role guards). Suite: 105 passing.
- **Dispatch restart fix**: the E2E smoke test against the live dev stack caught a production
  bug — `DispatchWorker.ensureGroup()` matched `BUSYGROUP` only on the top-level exception
  message, but Spring wraps the Redis error in a cause chain, so every application restart
  against a live stream silently skipped reading (dispatch stalled with growing stream lag
  while all schedulers looked idle). Fixed by walking the cause chain, logging unexpected
  group-ensure failures, plus a regression test that starts a fresh worker against an existing
  group. Suite: **106 passing**.
- **Operations dashboard (C5)**: `frontend/` — Vite + React 18 + TypeScript, served same-origin
  (dev proxy with configurable `BACKEND_PROXY`, nginx in Docker with `proxy_buffering off` for
  SSE). Pages: login, polling orders board with status filter, order detail driven by a
  fetch-based SSE reader (EventSource cannot set auth headers), riders fleet, dispatch health.
  The SSE reader gained a heartbeat **silence watchdog** (found during the smoke test: a proxy
  can hold a client response open after the upstream dies, so the UI claimed `CONNECTED` on a
  dead pipe) — 35 s without any byte surfaces an error with a Retry button instead. Explicit
  loading/error/empty states everywhere, single tomato accent, no gradients/emoji.
  Tests: 34 (SSE parser, stream watchdog, api client, formatting, auth/board pages), all
  passing; `npm run build` clean; multi-stage Dockerfile image build verified.
- **E2E browser smoke test** (real backend :8081 + Vite :5173, seeded through the API): login →
  orders board → order placed, signed-webhook paid, accepted, ready → dispatch offered → rider
  accepted → assignment visible → live stream rendered `PICKED UP (ETA 17 min)`, phase flip
  `TO DESTINATION`, `DELIVERED (ETA <1 min)` in real time → riders and dispatch pages correct,
  zero console errors across the whole tour.

## Commits (pushed to origin/main)

| Commit  | Subject |
|---------|---------|
| b4f028c | chore: initialize repository structure |
| 570fddb | build: configure spring boot backend build |
| 203c99d | feat(config): bootstrap application, configuration and core schema |
| f8092b8 | feat(common): add consistent api error handling |
| 6dd358d | feat(auth): implement jwt authentication and role authorization |
| 5ece52a | chore: normalize line endings with gitattributes |
| d68101a | fix(auth): expose login expiry as expiresIn |
| 6ce2a60 | test(auth): add jwt authentication integration tests |
| 40d6b57 | build: drop unused redis testcontainers dependency |
| 76d031d | feat(admin): add controlled actor provisioning for restaurants and riders |
| 70052c1 | test(admin): add actor provisioning and authorization tests |
| 7c4518d | fix(test): keep testcontainers alive across test classes |
| bd4fce5 | feat(order): add idempotent order creation and state machine |
| a1433b3 | feat(payment): verify signed webhooks with replay protection |
| 9365db2 | test(order): add order lifecycle and payment webhook integration tests |
| 1dd9fb8 | docs: record phase 1 and 2 verified progress |
| 08ad22a | feat(rider): ingest live locations into redis geo with offline detection |
| 41a3464 | test(rider): cover location ingestion, geo search and offline detection |
| 2b42e92 | docs: record phase 3 verified progress |
| 893efff | feat(dispatch): add transactional outbox schema and order-transition hooks |
| f432c77 | feat(dispatch): relay outbox to redis stream with worker, offers and dead letters |
| 720d3c5 | feat(dispatch): expose rider offer API - inbox, accept and reject |
| 3213c46 | test(dispatch): cover outbox pipeline, acceptance races and dead letters |
| 3044d4a | docs: record phase 4 verified progress |
| 47a7b44 | feat(eta): compute real delivery eta from live rider geometry |
| 70f9218 | feat(tracking): stream live order state over sse with after-commit events |
| 7ccdf9d | feat(support): grounded ai support assistant with tool-calling loop |
| 11227ff | fix(dispatch): recognise existing consumer group after restart |
| 8f4c13b | feat(dashboard): operations dashboard with live sse order tracking |

(Intermediate commits bd4fce5, a1433b3, 08ad22a, 893efff, f432c77, 720d3c5, 47a7b44,
70f9218, 7ccdf9d, 11227ff and 8f4c13b were each verified to pass the full test suite in a
clean worktree; 8f4c13b additionally verified with `npm ci && npm run build && npm test`.)

## Outstanding / next tasks

1. **Phase 6**: simulator/load report, eval actors endpoint, CI workflow, deployment
   preparation, full documentation set (README/ARCHITECTURE/DESIGN/TESTING/AI_USAGE/CHANGELOG/
   AGENTS/.env.example), compose frontend profile wiring.
