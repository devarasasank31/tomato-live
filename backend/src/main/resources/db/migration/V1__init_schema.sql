-- Core schema: identities, actors, orders, payments.
CREATE TABLE users (
    id              UUID PRIMARY KEY,
    email           VARCHAR(255) NOT NULL UNIQUE,
    password_hash   VARCHAR(100) NOT NULL,
    role            VARCHAR(20)  NOT NULL CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN')),
    display_name    VARCHAR(120) NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE customers (
    id           UUID PRIMARY KEY,
    user_id      UUID NOT NULL UNIQUE REFERENCES users (id),
    default_lat  DOUBLE PRECISION,
    default_lng  DOUBLE PRECISION,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE restaurants (
    id           UUID PRIMARY KEY,
    user_id      UUID NOT NULL UNIQUE REFERENCES users (id),
    name         VARCHAR(160) NOT NULL,
    address      VARCHAR(255) NOT NULL,
    lat          DOUBLE PRECISION NOT NULL,
    lng          DOUBLE PRECISION NOT NULL,
    status       VARCHAR(20) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'CLOSED')),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_restaurants_user ON restaurants (user_id);

CREATE TABLE riders (
    id                UUID PRIMARY KEY,
    user_id           UUID NOT NULL UNIQUE REFERENCES users (id),
    name              VARCHAR(120) NOT NULL,
    capacity          INTEGER NOT NULL CHECK (capacity > 0),
    active_load       INTEGER NOT NULL DEFAULT 0 CHECK (active_load >= 0),
    status            VARCHAR(20) NOT NULL DEFAULT 'OFFLINE' CHECK (status IN ('ONLINE', 'OFFLINE')),
    last_lat          DOUBLE PRECISION,
    last_lng          DOUBLE PRECISION,
    last_location_at  TIMESTAMPTZ,
    last_seen_at      TIMESTAMPTZ,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_active_load_capacity CHECK (active_load <= capacity)
);
CREATE INDEX idx_riders_status ON riders (status);

CREATE TABLE orders (
    id                 UUID PRIMARY KEY,
    customer_id        UUID NOT NULL REFERENCES customers (id),
    restaurant_id      UUID NOT NULL REFERENCES restaurants (id),
    assigned_rider_id  UUID REFERENCES riders (id),
    status             VARCHAR(20) NOT NULL DEFAULT 'PLACED'
                       CHECK (status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')),
    payment_status     VARCHAR(20) NOT NULL DEFAULT 'PENDING'
                       CHECK (payment_status IN ('PENDING', 'PAID', 'FAILED', 'REFUNDED')),
    currency           VARCHAR(3)  NOT NULL DEFAULT 'INR',
    subtotal_cents     BIGINT      NOT NULL CHECK (subtotal_cents >= 0),
    delivery_fee_cents BIGINT      NOT NULL CHECK (delivery_fee_cents >= 0),
    total_cents        BIGINT      NOT NULL CHECK (total_cents >= 0),
    destination_lat    DOUBLE PRECISION NOT NULL,
    destination_lng    DOUBLE PRECISION NOT NULL,
    destination_address VARCHAR(255) NOT NULL,
    eta_seconds        INTEGER,
    eta_distance_meters INTEGER,
    eta_updated_at     TIMESTAMPTZ,
    cancel_reason      VARCHAR(255),
    version            BIGINT      NOT NULL DEFAULT 0,
    placed_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    accepted_at        TIMESTAMPTZ,
    ready_at           TIMESTAMPTZ,
    picked_up_at       TIMESTAMPTZ,
    delivered_at       TIMESTAMPTZ,
    cancelled_at       TIMESTAMPTZ,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_orders_customer ON orders (customer_id, created_at DESC);
CREATE INDEX idx_orders_restaurant ON orders (restaurant_id, created_at DESC);
CREATE INDEX idx_orders_rider ON orders (assigned_rider_id);
CREATE INDEX idx_orders_status ON orders (status);

CREATE TABLE order_items (
    id            UUID PRIMARY KEY,
    order_id      UUID NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    name          VARCHAR(160) NOT NULL,
    unit_price_cents BIGINT NOT NULL CHECK (unit_price_cents >= 0),
    quantity      INTEGER NOT NULL CHECK (quantity > 0),
    line_total_cents BIGINT NOT NULL CHECK (line_total_cents >= 0)
);
CREATE INDEX idx_order_items_order ON order_items (order_id);

CREATE TABLE order_events (
    id           BIGSERIAL PRIMARY KEY,
    order_id     UUID NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    event_type   VARCHAR(40) NOT NULL,
    from_status  VARCHAR(20),
    to_status    VARCHAR(20),
    actor_role   VARCHAR(20),
    actor_id     UUID,
    message      VARCHAR(500),
    payload      JSONB,
    occurred_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_order_events_order ON order_events (order_id, id);

-- Idempotent order creation: one row per Idempotency-Key, bound to the created order.
CREATE TABLE idempotency_records (
    idempotency_key VARCHAR(128) PRIMARY KEY,
    request_hash    VARCHAR(64) NOT NULL,
    order_id        UUID NOT NULL REFERENCES orders (id),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE payments (
    id            UUID PRIMARY KEY,
    order_id      UUID NOT NULL UNIQUE REFERENCES orders (id),
    amount_cents  BIGINT NOT NULL CHECK (amount_cents >= 0),
    currency      VARCHAR(3) NOT NULL,
    status        VARCHAR(20) NOT NULL DEFAULT 'PENDING'
                  CHECK (status IN ('PENDING', 'PAID', 'FAILED', 'REFUNDED')),
    provider_ref  VARCHAR(120),
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_payments_status ON payments (status);

-- Webhook event ledger: unique event ids make replayed deliveries a no-op.
CREATE TABLE webhook_events (
    event_id      VARCHAR(128) PRIMARY KEY,
    event_type    VARCHAR(80) NOT NULL,
    order_id      UUID,
    payload       JSONB NOT NULL,
    received_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    processed_at  TIMESTAMPTZ
);

CREATE TABLE admin_audit (
    id           BIGSERIAL PRIMARY KEY,
    actor_id     UUID NOT NULL,
    action       VARCHAR(80) NOT NULL,
    detail       VARCHAR(500),
    occurred_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
