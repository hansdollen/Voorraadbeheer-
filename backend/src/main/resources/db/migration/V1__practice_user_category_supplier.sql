-- implements: [E1, E2, E3, E8, AS11, T3]
-- Conventies (database.conventions): uuid PK (v7 gegenereerd door de app), timestamptz, geld bigint cent,
-- aantallen numeric(12,3), factoren numeric(12,6). Tenant-tabellen: practice_id NOT NULL + RLS (V6).

CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE TABLE practice (
    id                      uuid PRIMARY KEY,
    name                    varchar(120) NOT NULL,
    timezone                text NOT NULL DEFAULT 'Europe/Amsterdam',
    notify_time             time NOT NULL DEFAULT '07:00',
    default_lead_time_days  int  NOT NULL DEFAULT 3 CHECK (default_lead_time_days BETWEEN 0 AND 60),
    default_safety_days     int  NOT NULL DEFAULT 7 CHECK (default_safety_days BETWEEN 0 AND 90),
    created_at              timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE app_user (
    id              uuid PRIMARY KEY,
    practice_id     uuid NOT NULL REFERENCES practice(id),
    email           text NOT NULL,
    name            text NOT NULL,
    role            text NOT NULL CHECK (role IN ('R1', 'R2')),
    status          text NOT NULL DEFAULT 'invited' CHECK (status IN ('invited', 'active', 'deactivated')),
    notify_email    boolean NOT NULL DEFAULT true,
    password_hash   text,
    totp_secret_enc bytea,
    totp_enabled    boolean NOT NULL DEFAULT false,
    last_login_at   timestamptz,
    created_at      timestamptz NOT NULL DEFAULT now(),
    version         int NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX app_user_practice_email_uq ON app_user (practice_id, lower(email));
CREATE INDEX app_user_email_idx ON app_user (lower(email));

CREATE TABLE category (
    id          uuid PRIMARY KEY,
    practice_id uuid REFERENCES practice(id),   -- NULL = systeemlijst (AS11)
    name        text NOT NULL
);
CREATE UNIQUE INDEX category_name_uq ON category (coalesce(practice_id, '00000000-0000-0000-0000-000000000000'::uuid), lower(name));

INSERT INTO category (id, practice_id, name) VALUES
    ('0193a000-0000-7000-8000-000000000001', NULL, 'Handschoenen'),
    ('0193a000-0000-7000-8000-000000000002', NULL, 'Mondmaskers'),
    ('0193a000-0000-7000-8000-000000000003', NULL, 'Desinfectie'),
    ('0193a000-0000-7000-8000-000000000004', NULL, 'Composiet/vulmateriaal'),
    ('0193a000-0000-7000-8000-000000000005', NULL, 'Cement'),
    ('0193a000-0000-7000-8000-000000000006', NULL, 'Anesthesie'),
    ('0193a000-0000-7000-8000-000000000007', NULL, 'Endo'),
    ('0193a000-0000-7000-8000-000000000008', NULL, 'Preventie/prophylaxe'),
    ('0193a000-0000-7000-8000-000000000009', NULL, 'Wegwerp'),
    ('0193a000-0000-7000-8000-00000000000a', NULL, 'Röntgen'),
    ('0193a000-0000-7000-8000-00000000000b', NULL, 'Instrumenten'),
    ('0193a000-0000-7000-8000-00000000000c', NULL, 'Overig');

CREATE TABLE supplier (
    id              uuid PRIMARY KEY,
    practice_id     uuid NOT NULL REFERENCES practice(id),
    name            text NOT NULL,
    vat_number      text,
    aliases         text[] NOT NULL DEFAULT '{}',
    lead_time_days  int CHECK (lead_time_days BETWEEN 0 AND 60),
    created_at      timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX supplier_practice_name_idx ON supplier (practice_id, name);
