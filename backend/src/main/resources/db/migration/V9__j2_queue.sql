-- implements: [J2, TH1, TH6, T14] — de extractiejob moet weten welke facturen (van welke praktijk) aan de beurt zijn,
-- vóórdat er een praktijk-context is. Alleen deze SECURITY DEFINER-functie ziet dat (id + praktijk, verder niets);
-- het werk zelf gebeurt daarna per factuur onder de eigen praktijk (RLS).
CREATE POLICY j2_definer_read ON invoice FOR SELECT TO CURRENT_USER USING (true);

CREATE FUNCTION j2_due_invoices(p_now timestamptz, p_limit int)
RETURNS TABLE (id uuid, practice_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public AS $$
    SELECT i.id, i.practice_id FROM invoice i
    WHERE i.status IN ('uploaded', 'extracting') AND i.next_attempt_at <= p_now
    ORDER BY i.next_attempt_at
    LIMIT least(greatest(p_limit, 0), 100)
$$;
REVOKE ALL ON FUNCTION j2_due_invoices(timestamptz, int) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION j2_due_invoices(timestamptz, int) TO ${app_role};
