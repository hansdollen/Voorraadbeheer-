-- implements: [E6, E7, DR8, DR9, AS29, T3]
CREATE TABLE product (
    id                      uuid PRIMARY KEY,
    practice_id             uuid NOT NULL REFERENCES practice(id),
    name                    text NOT NULL,
    category_id             uuid NOT NULL REFERENCES category(id),
    stock_unit              text NOT NULL,
    lead_time_days          int CHECK (lead_time_days BETWEEN 0 AND 60),
    safety_days             int CHECK (safety_days BETWEEN 0 AND 90),
    usage_override_per_day  numeric(10,4) CHECK (usage_override_per_day IS NULL OR usage_override_per_day >= 0),
    tracking                boolean NOT NULL DEFAULT true,
    status                  text NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'merged', 'archived')),
    merged_into             uuid REFERENCES product(id),
    merge_factor            numeric(12,6) CHECK (merge_factor IS NULL OR merge_factor > 0),
    merged_at               date,
    last_unit_price_cents   bigint,
    created_at              timestamptz NOT NULL DEFAULT now(),
    updated_at              timestamptz NOT NULL DEFAULT now(),
    version                 int NOT NULL DEFAULT 0,
    -- DR9: merged <=> doel + factor + datum; nooit naar zichzelf
    CONSTRAINT product_merge_consistent CHECK (
        (status = 'merged') = (merged_into IS NOT NULL AND merge_factor IS NOT NULL AND merged_at IS NOT NULL)
    ),
    CONSTRAINT product_merge_not_self CHECK (merged_into IS NULL OR merged_into <> id)
);
CREATE INDEX product_practice_status_cat_idx ON product (practice_id, status, category_id);
CREATE INDEX product_name_trgm_idx ON product USING gin (lower(name) gin_trgm_ops);

CREATE TABLE supplier_article (
    id                      uuid PRIMARY KEY,
    practice_id             uuid NOT NULL REFERENCES practice(id),
    supplier_id             uuid NOT NULL REFERENCES supplier(id),
    supplier_sku            text,
    normalized_description  text NOT NULL,
    brand                   text,
    order_unit              text NOT NULL,
    -- DR8: aantal voorraadeenheden per besteleenheid, > 0 en <= 10000
    units_per_pack          numeric(12,6) NOT NULL CHECK (units_per_pack > 0 AND units_per_pack <= 10000),
    product_id              uuid NOT NULL REFERENCES product(id),
    confirmed_count         int NOT NULL DEFAULT 0 CHECK (confirmed_count >= 0),
    last_seen_at            timestamptz NOT NULL DEFAULT now(),
    version                 int NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX supplier_article_sku_uq ON supplier_article (practice_id, supplier_id, supplier_sku) WHERE supplier_sku IS NOT NULL;
CREATE UNIQUE INDEX supplier_article_desc_uq ON supplier_article (practice_id, supplier_id, normalized_description) WHERE supplier_sku IS NULL;
CREATE INDEX supplier_article_product_idx ON supplier_article (product_id);
