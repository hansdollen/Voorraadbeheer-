-- implements: [TH1, TH6, AC3, T4]
-- Tenant-isolatie, tweede laag naast de repository-filter: practice_id = app.practice_id (SET LOCAL per transactie).
-- Zonder context: NULL -> 0 rijen. FORCE zodat ook de tabel-eigenaar eraan vastzit (behalve superuser/BYPASSRLS).
CREATE FUNCTION current_practice_id() RETURNS uuid LANGUAGE sql STABLE AS $$
    SELECT nullif(current_setting('app.practice_id', true), '')::uuid
$$;

ALTER TABLE practice ENABLE ROW LEVEL SECURITY;
ALTER TABLE practice FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant ON practice USING (id = current_practice_id()) WITH CHECK (id = current_practice_id());

DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['app_user', 'supplier', 'product', 'supplier_article', 'invoice', 'invoice_line',
                             'stock_count', 'stock_movement', 'consumption_estimate', 'alert', 'audit_event']
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format('CREATE POLICY tenant ON %I USING (practice_id = current_practice_id()) '
                       'WITH CHECK (practice_id = current_practice_id())', t);
    END LOOP;
END
$$;

-- category: systeemlijst (practice_id NULL) gedeeld lezen; schrijven alleen in eigen praktijk
ALTER TABLE category ENABLE ROW LEVEL SECURITY;
ALTER TABLE category FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_read ON category FOR SELECT USING (practice_id IS NULL OR practice_id = current_practice_id());
CREATE POLICY tenant_write ON category FOR INSERT WITH CHECK (practice_id = current_practice_id());
CREATE POLICY tenant_update ON category FOR UPDATE USING (practice_id = current_practice_id()) WITH CHECK (practice_id = current_practice_id());
