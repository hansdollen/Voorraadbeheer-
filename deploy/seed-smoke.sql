-- implements: [AC59, T25] — alleen voor lokaal/staging-smoke: één praktijk + assistent (R2, geen MFA). Wachtwoord "Correct-Paard-Batterij-42" als argon2id-hash.
INSERT INTO practice(id, name) VALUES ('00000000-0000-7000-8000-0000000000a1', 'Praktijk smoke') ON CONFLICT DO NOTHING;
INSERT INTO app_user(id, practice_id, email, name, role, status, password_hash)
VALUES ('00000000-0000-7000-8000-0000000000a2', '00000000-0000-7000-8000-0000000000a1', 'smoke@voorraad.test', 'Smoke Assistent', 'R2', 'active',
        '$argon2id$v=19$m=19456,t=2,p=1$7V0YK6E3Oz7UbLqnfnBYCw$YFQA3ciZh6z+Qbtk+eLDhZ3SbUFN0NTzJIvAueTHx4o')
ON CONFLICT DO NOTHING;
