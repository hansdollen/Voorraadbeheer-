-- implements: [T28, DR2] — 'telling onlogisch' (DR2 telling-methode gaf negatief verbruik) zichtbaar maken in E11
ALTER TABLE consumption_estimate ADD COLUMN count_inconsistent boolean NOT NULL DEFAULT false;
