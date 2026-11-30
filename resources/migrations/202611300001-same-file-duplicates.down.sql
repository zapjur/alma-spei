DO $$ BEGIN
 IF EXISTS (SELECT 1 FROM import_review_decisions WHERE financial->>'disposition'='same-file')
    OR EXISTS (SELECT 1 FROM import_review_events WHERE before_value->'financial'->>'disposition'='same-file'
                  OR after_value->'financial'->>'disposition'='same-file')
 THEN RAISE EXCEPTION 'Cannot downgrade a database with same-file duplicate history'; END IF;
END $$;
--;;
ALTER TABLE import_review_decisions DROP CONSTRAINT import_review_duplicate_locator,
 DROP CONSTRAINT import_review_financial_complete,
 ADD CONSTRAINT import_review_financial_complete CHECK (
 NOT complete OR (kind<>'unresolved' AND financial IS NOT NULL
   AND financial->>'currency' ~ '^[A-Z]{3}$' AND length(btrim(financial->>'evidence')) BETWEEN 1 AND 500
   AND financial->>'disposition' IN ('new','existing') AND financial->'overlap-checked'='true'::jsonb) IS TRUE
);
