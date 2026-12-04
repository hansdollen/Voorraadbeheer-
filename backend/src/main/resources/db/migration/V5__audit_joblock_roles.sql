-- implements: [E13, AC1, TH14, T3] + database.tables.job_lock
CREATE TABLE audit_event (
    id          uuid PRIMARY KEY,
    practice_id uuid NOT NULL REFERENCES practice(id),
    user_id     uuid REFERENCES app_user(id),
    action      text NOT NULL,
    entity      text NOT NULL,
    entity_id   uuid NOT NULL,
    before      jsonb,
    after       jsonb,
    at          timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX audit_event_practice_at_idx ON audit_event (practice_id, at DESC);

-- ShedLock (J1 maar één keer bij meerdere instances)
CREATE TABLE shedlock (
    name        varchar(64) PRIMARY KEY,
    lock_until  timestamptz NOT NULL,
    locked_at   timestamptz NOT NULL,
    locked_by   varchar(255) NOT NULL
);

-- Append-only: trigger weigert UPDATE/DELETE/TRUNCATE, ook voor de eigenaar (E9.rule, security.audit.visibility)
CREATE FUNCTION forbid_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only: % niet toegestaan', TG_TABLE_NAME, TG_OP
        USING ERRCODE = 'restrict_violation';
END;
$$;

CREATE TRIGGER stock_movement_append_only BEFORE UPDATE OR DELETE ON stock_movement
    FOR EACH ROW EXECUTE FUNCTION forbid_mutation();
CREATE TRIGGER stock_movement_no_truncate BEFORE TRUNCATE ON stock_movement
    FOR EACH STATEMENT EXECUTE FUNCTION forbid_mutation();
CREATE TRIGGER audit_event_append_only BEFORE UPDATE OR DELETE ON audit_event
    FOR EACH ROW EXECUTE FUNCTION forbid_mutation();
CREATE TRIGGER audit_event_no_truncate BEFORE TRUNCATE ON audit_event
    FOR EACH STATEMENT EXECUTE FUNCTION forbid_mutation();

-- DB-rol van de applicatie (${app_role}): beheerder maakt de login-rol; hier alleen NOLOGIN als vangnet + rechten.
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${app_role}') THEN
        CREATE ROLE ${app_role} NOLOGIN;
    END IF;
END
$$;

GRANT USAGE ON SCHEMA public TO ${app_role};
GRANT SELECT, INSERT, UPDATE ON practice, app_user, supplier, category, product, supplier_article,
    invoice, invoice_line, stock_count, alert, shedlock TO ${app_role};
GRANT DELETE ON shedlock TO ${app_role};
GRANT SELECT, INSERT, UPDATE, DELETE ON consumption_estimate TO ${app_role};   -- afgeleid, herberekenbaar
GRANT SELECT, INSERT ON stock_movement, audit_event TO ${app_role};           -- append-only
