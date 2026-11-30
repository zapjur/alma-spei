DO $$ BEGIN
 IF EXISTS (SELECT 1 FROM donor_merges)
 THEN RAISE EXCEPTION 'Cannot downgrade a database with donor merge history'; END IF;
END $$;
--;;
REVOKE UPDATE (donor_id, version) ON donations FROM alma_spei_app;
--;;
DROP TABLE donor_merge_payments;
--;;
DROP TABLE donor_merges;
