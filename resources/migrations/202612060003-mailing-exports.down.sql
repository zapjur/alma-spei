DO $$ BEGIN
 IF EXISTS (SELECT 1 FROM mailing_exports)
 THEN RAISE EXCEPTION 'Cannot downgrade a database with mailing export history'; END IF;
END $$;
--;;
DROP TABLE mailing_exports;
