# Progress log

Living record of verified engineering progress. Updated after each independently meaningful task.
Commands listed here were actually executed; outcomes are recorded as observed.

## Current phase

**Phase 4 — async dispatch (outbox → Redis Streams → offers).** Phases 1, 2 and 3 are
complete and verified.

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

(Intermediate commits bd4fce5, a1433b3 and 08ad22a were each verified to compile in a clean
worktree.)

## Outstanding / next tasks

1. **Phase 4**: transactional outbox → Redis Streams → dispatch worker, rider offers (30 s),
   atomic acceptance with row locks, capacity enforcement, retry/DLQ, concurrency tests.
2. **Phase 5**: SSE tracking, ETA engine, AI support tools, React operations dashboard.
3. **Phase 6**: simulator, load report, CI, deployment preparation, full documentation set.
