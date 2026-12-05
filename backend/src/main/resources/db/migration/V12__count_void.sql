-- implements: [E9, E10, PA4, AC142, T40] — telling intrekken (voided_*), bron van een telling (manual|import), grootboektype count_void
-- E10: intrekken = voided_* eenmalig van null naar gevuld; verder is een telling onveranderlijk (geen DELETE, geen andere UPDATE)
ALTER TABLE stock_count
    ADD COLUMN source      text NOT NULL DEFAULT 'manual' CHECK (source IN ('manual', 'import')),
    ADD COLUMN voided_at   timestamptz,
    ADD COLUMN voided_by   uuid REFERENCES app_user(id),
    ADD COLUMN void_reason text,
    ADD CONSTRAINT stock_count_void_complete CHECK ((voided_at IS NULL) = (voided_by IS NULL) AND (voided_at IS NULL) = (void_reason IS NULL)),
    ADD CONSTRAINT stock_count_void_reason CHECK (void_reason IS NULL OR char_length(btrim(void_reason)) BETWEEN 3 AND 200);

CREATE INDEX stock_count_product_valid_idx ON stock_count (product_id, counted_on DESC, created_at DESC) WHERE voided_at IS NULL;

CREATE FUNCTION stock_count_only_void() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE'
       AND OLD.voided_at IS NULL AND NEW.voided_at IS NOT NULL
       AND (to_jsonb(NEW) - 'voided_at' - 'voided_by' - 'void_reason') = (to_jsonb(OLD) - 'voided_at' - 'voided_by' - 'void_reason') THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'stock_count: alleen intrekken is toegestaan (%)', TG_OP USING ERRCODE = 'restrict_violation';
END;
$$;

CREATE TRIGGER stock_count_void_only BEFORE UPDATE OR DELETE ON stock_count
    FOR EACH ROW EXECUTE FUNCTION stock_count_only_void();
CREATE TRIGGER stock_count_no_truncate BEFORE TRUNCATE ON stock_count
    FOR EACH STATEMENT EXECUTE FUNCTION forbid_mutation();

-- E9: count_void keert de count_correction van een ingetrokken telling om
ALTER TABLE stock_movement DROP CONSTRAINT stock_movement_type_check;
ALTER TABLE stock_movement ADD CONSTRAINT stock_movement_type_check
    CHECK (type IN ('receipt', 'count_correction', 'count_void', 'manual_adjustment', 'reversal'));
ALTER TABLE stock_movement DROP CONSTRAINT stock_movement_source;
ALTER TABLE stock_movement ADD CONSTRAINT stock_movement_source CHECK (
    (type IN ('receipt', 'reversal') AND invoice_line_id IS NOT NULL AND units_per_pack_used IS NOT NULL)
    OR (type IN ('count_correction', 'count_void') AND stock_count_id IS NOT NULL)
    OR type = 'manual_adjustment'
);
