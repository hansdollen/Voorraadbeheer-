-- implements: [A22, TH1, T6] — login zoekt een gebruiker vóórdat de praktijk bekend is.
-- Alleen deze SECURITY DEFINER-functie mag dat; de app-rol zelf blijft onder RLS (geen leesrecht buiten de eigen praktijk).
CREATE POLICY auth_definer_read ON app_user FOR SELECT TO CURRENT_USER USING (true);

CREATE FUNCTION auth_find_user(p_email text)
RETURNS TABLE (id uuid, practice_id uuid, password_hash text, status text, role text, totp_enabled boolean)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public AS $$
    SELECT u.id, u.practice_id, u.password_hash, u.status, u.role, u.totp_enabled
    FROM app_user u WHERE lower(u.email) = lower(p_email)
    ORDER BY u.created_at
$$;
REVOKE ALL ON FUNCTION auth_find_user(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION auth_find_user(text) TO ${app_role};
