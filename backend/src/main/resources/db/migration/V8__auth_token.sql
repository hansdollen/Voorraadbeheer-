-- implements: [A22, W6, AC17, AC18, T8] — eenmalige tokens voor uitnodiging (72 u) en reset (1 u); alleen SHA-256-hash opgeslagen
CREATE TABLE auth_token (
    id          uuid PRIMARY KEY,
    practice_id uuid NOT NULL REFERENCES practice(id),
    user_id     uuid NOT NULL REFERENCES app_user(id),
    kind        text NOT NULL CHECK (kind IN ('invite', 'reset')),
    token_hash  bytea NOT NULL UNIQUE CHECK (length(token_hash) = 32),
    expires_at  timestamptz NOT NULL,
    used_at     timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX auth_token_user_idx ON auth_token (user_id, kind);

ALTER TABLE auth_token ENABLE ROW LEVEL SECURITY;
ALTER TABLE auth_token FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant ON auth_token USING (practice_id = current_practice_id()) WITH CHECK (practice_id = current_practice_id());
CREATE POLICY auth_definer_read ON auth_token FOR SELECT TO CURRENT_USER USING (true);
GRANT SELECT, INSERT, UPDATE ON auth_token TO ${app_role};

-- anonieme stap (link uit mail): token -> praktijk, daarna verder onder tenant-context
CREATE FUNCTION auth_find_token(p_hash bytea)
RETURNS TABLE (id uuid, practice_id uuid, user_id uuid, kind text, expires_at timestamptz, used_at timestamptz)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public AS $$
    SELECT t.id, t.practice_id, t.user_id, t.kind, t.expires_at, t.used_at FROM auth_token t WHERE t.token_hash = p_hash
$$;
REVOKE ALL ON FUNCTION auth_find_token(bytea) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION auth_find_token(bytea) TO ${app_role};
