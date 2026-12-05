-- implements: [PA6, E4, A1, T43] — E4.mime kent application/xml (los UBL 2.1-bestand)
ALTER TABLE invoice DROP CONSTRAINT invoice_mime_check;
ALTER TABLE invoice ADD CONSTRAINT invoice_mime_check
    CHECK (mime IN ('application/pdf', 'image/jpeg', 'image/png', 'image/heic', 'application/xml'));
