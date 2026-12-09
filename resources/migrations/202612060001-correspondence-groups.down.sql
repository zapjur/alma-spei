DO $$ BEGIN
 IF EXISTS (SELECT 1 FROM correspondence_groups) OR EXISTS (SELECT 1 FROM correspondence_group_members)
 THEN RAISE EXCEPTION 'Cannot downgrade a database with correspondence group data'; END IF;
END $$;
--;;
DROP TABLE correspondence_group_members;
--;;
DROP TABLE correspondence_groups;
