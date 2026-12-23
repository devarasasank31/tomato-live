-- Phase 4: asynchronous dispatch — transactional outbox, rider offers, dead letters.

-- Outbox rows are written in the same transaction as the order change that caused them,
-- then relayed to a Redis Stream by a background poller. Delivery to the stream is
-- at-least-once: a crash between XADD and marking the row published re-publishes the
-- event, which the idempotent dispatch worker tolerates.
CREATE TABLE dispatch_outbox (
    id            BIGSERIAL PRIMARY KEY,
    event_type    VARCHAR(40)  NOT NULL,
    aggregate_id  UUID         NOT NULL,
    payload       JSONB        NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    available_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at  TIMESTAMPTZ
);
-- Partial index for the relay's "due rows" scan.
CREATE INDEX idx_dispatch_outbox_due ON dispatch_outbox (available_at)
    WHERE published_at IS NULL;
CREATE INDEX idx_dispatch_outbox_aggregate ON dispatch_outbox (aggregate_id);

-- One live offer per order at a time. After an offer leaves the PENDING state
-- (expired, rejected, cancelled) a new offer may be created for the same order,
-- so uniqueness is a partial index rather than a table constraint.
CREATE TABLE rider_offers (
    id            BIGSERIAL PRIMARY KEY,
    order_id      UUID         NOT NULL REFERENCES orders (id),
    rider_id      UUID         NOT NULL REFERENCES riders (id),
    attempt       INTEGER      NOT NULL DEFAULT 1 CHECK (attempt > 0),
    status        VARCHAR(20)  NOT NULL DEFAULT 'PENDING'
                  CHECK (status IN ('PENDING', 'ACCEPTED', 'EXPIRED', 'REJECTED', 'CANCELLED')),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at    TIMESTAMPTZ  NOT NULL,
    responded_at  TIMESTAMPTZ
);
CREATE UNIQUE INDEX uq_rider_offers_pending ON rider_offers (order_id)
    WHERE status = 'PENDING';
CREATE INDEX idx_rider_offers_rider ON rider_offers (rider_id, status);
CREATE INDEX idx_rider_offers_expiry ON rider_offers (expires_at)
    WHERE status = 'PENDING';

-- Events whose processing kept failing land here instead of being retried forever,
-- so operators can inspect and replay them deliberately.
CREATE TABLE dispatch_dead_letters (
    id            BIGSERIAL PRIMARY KEY,
    event_type    VARCHAR(40),
    aggregate_id  UUID,
    -- VARCHAR, not JSONB: a dead letter must survive payloads that are not valid JSON.
    payload       VARCHAR(4000),
    reason        VARCHAR(500) NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_dispatch_dead_letters_type ON dispatch_dead_letters (event_type, created_at DESC);
