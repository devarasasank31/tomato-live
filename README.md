# Tomato Live

Real-time food delivery dispatch platform: customers place orders, restaurants accept and prepare
them, riders receive async dispatch offers, and customers track delivery live over Server-Sent
Events.

**Design target:** 50,000 orders/day, high-frequency rider location ingestion, nearest-rider
selection, atomic rider assignment, 30-second rider offers, dynamic ETA, signed payment webhooks,
and AI-assisted customer support grounded in real order data.

## Status

This repository is under active, phased development. See [`docs/PROGRESS.md`](docs/PROGRESS.md)
for the current phase, verified test results and outstanding work. Feature status is summarized in
[README § Feature status](#feature-status) and must stay accurate — unfinished work is listed as
unfinished.

## Stack

| Layer      | Technology |
|------------|------------|
| Backend    | Java 21, Spring Boot 3 (Web, Security, Data JPA, Validation, Actuator) |
| Database   | PostgreSQL + Flyway |
| Cache/Bus  | Redis (GEO, Streams) |
| API auth   | JWT (HS256), BCrypt password hashing |
| API docs   | OpenAPI / Swagger UI |
| Frontend   | React + TypeScript + Vite, Radix UI, custom design system |
| Tests      | JUnit 5, Mockito, Testcontainers (PostgreSQL + Redis) |
| Infra      | Docker, Docker Compose, GitHub Actions |

## Repository layout

```
tomato-live/
├── backend/          Spring Boot modular monolith (com.tomato.*)
├── frontend/         React operations dashboard
├── simulator/        Order/rider load simulator
├── docs/             Architecture, progress and testing reports
├── .github/workflows CI
├── docker-compose.yml
└── *.md              README, ARCHITECTURE, DESIGN, TESTING, AI_USAGE, ...
```

## Local setup

Prerequisites: Java 21, Maven 3.9+, Node 20+, Docker.

```bash
# 1. Infrastructure
docker compose up -d postgres redis

# 2. Backend (runs Flyway migrations on start)
cd backend && mvn spring-boot:run

# 3. Frontend
cd frontend && npm install && npm run dev
```

Backend: http://localhost:8080 — Swagger UI at `/swagger-ui.html`, health at `/actuator/health`.

## Environment configuration

Copy `.env.example` to `.env` and set `JWT_SECRET` (≥ 32 bytes) before any shared deployment.
The webhook secret and LLM credentials are read from environment variables only and are never
committed.

## Testing

```bash
cd backend && mvn verify          # unit + Testcontainers integration tests
cd frontend && npm test           # frontend tests
```

## API documentation

Swagger UI is served at `/swagger-ui.html` and the OpenAPI document at `/v3/api-docs`.

## AI usage disclosure

See [AI_USAGE.md](AI_USAGE.md).

## License

Private / unlicensed unless stated otherwise.
