-- implements: [J1, AS25, W4, TH6, TH13, T31] — dagjob per praktijk: eenmaal-per-dag-claims op de praktijk zelf,
-- 'levering uitgebleven?' op de melding, en een lijst van praktijken (SECURITY DEFINER, alleen id + tijdzone + meldtijd).
ALTER TABLE alert ADD COLUMN overdue boolean NOT NULL DEFAULT false;
ALTER TABLE practice ADD COLUMN j1_last_on date, ADD COLUMN digest_last_on date;

CREATE POLICY j1_definer_read ON practice FOR SELECT TO CURRENT_USER USING (true);

CREATE FUNCTION j1_practices()
RETURNS TABLE (id uuid, timezone text, notify_time time)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public AS $$
    SELECT p.id, p.timezone, p.notify_time FROM practice p ORDER BY p.id
$$;
REVOKE ALL ON FUNCTION j1_practices() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION j1_practices() TO ${app_role};
