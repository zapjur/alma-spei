-- Replace the existing completion check without depending on its generated name.
DO $$
DECLARE constraint_name text;
BEGIN
 SELECT conname INTO STRICT constraint_name FROM pg_constraint
 WHERE conrelid='import_review_decisions'::regclass AND contype='c'
   AND pg_get_constraintdef(oid) LIKE '%NOT complete%'
   AND pg_get_constraintdef(oid) LIKE '%overlap-checked%';
 EXECUTE format('ALTER TABLE import_review_decisions DROP CONSTRAINT %I', constraint_name);
END $$;
--;;
ALTER TABLE import_review_decisions ADD CONSTRAINT import_review_financial_complete CHECK (
 NOT complete OR (kind<>'unresolved' AND financial IS NOT NULL
   AND financial->>'currency' ~ '^[A-Z]{3}$' AND length(btrim(financial->>'evidence')) BETWEEN 1 AND 500
   AND financial->>'disposition' IN ('new','existing','same-file') AND financial->'overlap-checked'='true'::jsonb) IS TRUE
);
--;;
ALTER TABLE import_review_decisions ADD CONSTRAINT import_review_duplicate_locator CHECK (
 CASE WHEN financial->>'disposition' = 'same-file' THEN
 ((jsonb_typeof(financial->'duplicate-of') = 'object'
   AND jsonb_typeof(financial->'duplicate-of'->'worksheet') = 'number'
   AND jsonb_typeof(financial->'duplicate-of'->'row') = 'number'
   AND jsonb_typeof(financial->'duplicate-of'->'version') = 'number'
   AND financial->'duplicate-of'->>'worksheet' ~ '^[1-9][0-9]*$'
   AND financial->'duplicate-of'->>'row' ~ '^[1-9][0-9]*$'
   AND financial->'duplicate-of'->>'version' ~ '^[1-9][0-9]*$'
   AND (financial->'duplicate-of'->>'worksheet', financial->'duplicate-of'->>'row') <>
       (worksheet_index::text,row_number::text)) IS TRUE)
 ELSE NOT coalesce(financial ? 'duplicate-of', false) END
);
