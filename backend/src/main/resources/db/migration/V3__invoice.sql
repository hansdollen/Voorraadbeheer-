-- implements: [E4, E5, DR5, T3]
CREATE TABLE invoice (
    id                  uuid PRIMARY KEY,
    practice_id         uuid NOT NULL REFERENCES practice(id),
    supplier_id         uuid REFERENCES supplier(id),
    invoice_number      text,
    invoice_date        date,
    is_credit_note      boolean NOT NULL DEFAULT false,
    total_excl_cents    bigint,
    vat_cents           bigint,
    total_incl_cents    bigint,
    currency            char(3) NOT NULL DEFAULT 'EUR' CHECK (currency = 'EUR'),
    file_key            text NOT NULL,
    file_sha256         char(64) NOT NULL CHECK (file_sha256 ~ '^[0-9a-f]{64}$'),
    mime                text NOT NULL CHECK (mime IN ('application/pdf', 'image/jpeg', 'image/png', 'image/heic')),
    source              text NOT NULL DEFAULT 'upload' CHECK (source IN ('upload')),
    status              text NOT NULL CHECK (status IN
                            ('uploaded', 'extracting', 'needs_review', 'extraction_failed', 'booked', 'rejected', 'reversed')),
    uploaded_by         uuid NOT NULL REFERENCES app_user(id),
    booked_by           uuid REFERENCES app_user(id),
    booked_at           timestamptz,
    extraction_model    text NOT NULL,
    prompt_version      text,
    extraction_error    text,
    extraction_attempts int NOT NULL DEFAULT 0,
    next_attempt_at     timestamptz,
    sum_check           text NOT NULL DEFAULT 'unknown' CHECK (sum_check IN ('ok', 'mismatch', 'unknown')),
    status_reason       text,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    version             int NOT NULL DEFAULT 0       -- optimistic locking (nfr.concurrency)
);
-- DR5: zelfde bestand geweigerd, behalve na terugdraaien (W7)
CREATE UNIQUE INDEX invoice_sha_uq ON invoice (practice_id, file_sha256) WHERE status <> 'reversed';
-- DR5: zelfde leverancier + nummer maar één keer geboekt
CREATE UNIQUE INDEX invoice_number_booked_uq ON invoice (practice_id, supplier_id, invoice_number)
    WHERE status = 'booked' AND invoice_number IS NOT NULL;
CREATE INDEX invoice_practice_status_created_idx ON invoice (practice_id, status, created_at DESC);
CREATE INDEX invoice_pending_idx ON invoice (status, next_attempt_at) WHERE status IN ('uploaded', 'extracting');

CREATE TABLE invoice_line (
    id                  uuid PRIMARY KEY,
    practice_id         uuid NOT NULL REFERENCES practice(id),
    invoice_id          uuid NOT NULL REFERENCES invoice(id),
    line_no             int NOT NULL CHECK (line_no >= 1),
    raw_description     text NOT NULL,
    supplier_sku        text,
    quantity            numeric(10,3) NOT NULL,
    unit_raw            text,
    unit_price_cents    bigint,
    discount_cents      bigint NOT NULL DEFAULT 0,
    line_total_cents    bigint,
    vat_rate            numeric(4,2) CHECK (vat_rate IS NULL OR vat_rate IN (0, 9, 21)),
    line_type           text NOT NULL CHECK (line_type IN ('product', 'shipping', 'discount', 'deposit', 'other')),
    product_id          uuid REFERENCES product(id),
    match_status        text CHECK (match_status IS NULL OR match_status IN ('auto_sku', 'ai_suggested', 'confirmed', 'new_product', 'ignored')),
    ai_confidence       numeric(3,2) CHECK (ai_confidence IS NULL OR ai_confidence BETWEEN 0 AND 1),
    units_per_pack      numeric(12,6) CHECK (units_per_pack IS NULL OR (units_per_pack > 0 AND units_per_pack <= 10000)),
    edited_by_user      boolean NOT NULL DEFAULT false,
    UNIQUE (invoice_id, line_no)
);
CREATE INDEX invoice_line_product_idx ON invoice_line (product_id);
