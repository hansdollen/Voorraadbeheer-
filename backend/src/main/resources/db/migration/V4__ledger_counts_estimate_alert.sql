-- implements: [E9, E10, E11, E12, DR1, AS26, T3]
CREATE TABLE stock_count (
    id                      uuid PRIMARY KEY,
    practice_id             uuid NOT NULL REFERENCES practice(id),
    product_id              uuid NOT NULL REFERENCES product(id),
    kind                    text NOT NULL CHECK (kind IN ('physical', 'merge')),
    counted_qty             numeric(12,3) NOT NULL CHECK (counted_qty >= 0),
    counted_on              date NOT NULL,          -- <= vandaag in tz van de praktijk: gecontroleerd in de app (A12)
    user_id                 uuid NOT NULL REFERENCES app_user(id),
    expected_qty_at_count   numeric(12,3) NOT NULL,
    created_at              timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX stock_count_product_idx ON stock_count (product_id, counted_on DESC, created_at DESC);

-- E9: append-only grootboek; voorraad = som (DR1)
CREATE TABLE stock_movement (
    id                  uuid PRIMARY KEY,
    practice_id         uuid NOT NULL REFERENCES practice(id),
    product_id          uuid NOT NULL REFERENCES product(id),
    type                text NOT NULL CHECK (type IN ('receipt', 'count_correction', 'manual_adjustment', 'reversal')),
    qty_delta           numeric(12,3) NOT NULL,                 -- in voorraadeenheid van het product
    order_qty           numeric(10,3),                          -- aantal zoals op factuur
    units_per_pack_used numeric(12,6) CHECK (units_per_pack_used IS NULL OR units_per_pack_used > 0),  -- DR8-snapshot
    occurred_on         date NOT NULL,
    invoice_line_id     uuid REFERENCES invoice_line(id),
    stock_count_id      uuid REFERENCES stock_count(id),
    user_id             uuid REFERENCES app_user(id),
    reason              text,
    created_at          timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT stock_movement_reason CHECK (
        type <> 'manual_adjustment' OR (reason IS NOT NULL AND char_length(btrim(reason)) BETWEEN 3 AND 200)
    ),
    CONSTRAINT stock_movement_source CHECK (
        (type IN ('receipt', 'reversal') AND invoice_line_id IS NOT NULL AND units_per_pack_used IS NOT NULL)
        OR (type = 'count_correction' AND stock_count_id IS NOT NULL)
        OR type = 'manual_adjustment'
    )
);
CREATE INDEX stock_movement_product_day_idx ON stock_movement (practice_id, product_id, occurred_on);
CREATE INDEX stock_movement_line_idx ON stock_movement (invoice_line_id);

-- E11: afgeleid, volledig herberekenbaar
CREATE TABLE consumption_estimate (
    product_id              uuid PRIMARY KEY REFERENCES product(id),
    practice_id             uuid NOT NULL REFERENCES practice(id),
    daily_usage             numeric(10,4),
    method                  text NOT NULL CHECK (method IN ('manual', 'counts', 'orders', 'insufficient_data')),
    data_points             int NOT NULL DEFAULT 0,
    window_days             int NOT NULL DEFAULT 0,
    expected_qty            numeric(12,3) NOT NULL,
    reorder_point_qty       numeric(12,3),
    predicted_stockout_on   date,
    stock_status            text NOT NULL CHECK (stock_status IN ('ok', 'reorder_soon', 'reorder_now', 'out', 'unknown')),
    computed_at             timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE alert (
    id              uuid PRIMARY KEY,
    practice_id     uuid NOT NULL REFERENCES practice(id),
    product_id      uuid REFERENCES product(id),
    invoice_id      uuid REFERENCES invoice(id),
    kind            text NOT NULL CHECK (kind IN ('reorder_now', 'out_of_stock', 'extraction_failed', 'sum_mismatch')),
    status          text NOT NULL CHECK (status IN ('open', 'acknowledged', 'snoozed', 'resolved')),
    snoozed_until   date,
    acknowledged_at timestamptz,
    created_at      timestamptz NOT NULL DEFAULT now(),
    resolved_at     timestamptz,
    CONSTRAINT alert_subject CHECK (
        (kind IN ('reorder_now', 'out_of_stock') AND product_id IS NOT NULL AND invoice_id IS NULL)
        OR (kind IN ('extraction_failed', 'sum_mismatch') AND invoice_id IS NOT NULL AND product_id IS NULL)
    ),
    -- snoozed_until (vandaag+1..+30) wordt in A16 gevalideerd; vandaag hangt af van de tijdzone van de praktijk
    CONSTRAINT alert_resolved CHECK ((status = 'resolved') = (resolved_at IS NOT NULL))
);
-- E12: max 1 niet-afgehandelde melding per (onderwerp, soort)
CREATE UNIQUE INDEX alert_product_open_uq ON alert (product_id, kind)
    WHERE status IN ('open', 'acknowledged', 'snoozed') AND product_id IS NOT NULL;
CREATE UNIQUE INDEX alert_invoice_open_uq ON alert (invoice_id, kind)
    WHERE status IN ('open', 'acknowledged', 'snoozed') AND invoice_id IS NOT NULL;
CREATE INDEX alert_practice_status_idx ON alert (practice_id, status);
