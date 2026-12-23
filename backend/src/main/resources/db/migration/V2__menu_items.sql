-- Menu items for server-side price calculation, plus the payment event extension.
CREATE TABLE menu_items (
    id             UUID PRIMARY KEY,
    restaurant_id  UUID NOT NULL REFERENCES restaurants (id) ON DELETE CASCADE,
    name           VARCHAR(160) NOT NULL,
    price_cents    BIGINT NOT NULL CHECK (price_cents >= 0),
    available      BOOLEAN NOT NULL DEFAULT TRUE,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_menu_items_restaurant ON menu_items (restaurant_id);
