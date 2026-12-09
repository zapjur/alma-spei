DO $$ BEGIN
 IF EXISTS (SELECT 1 FROM donor_audit_events WHERE action='correspondence') OR EXISTS (SELECT 1 FROM donor_audit_changes WHERE field_name='correspondence_group') OR EXISTS (SELECT 1 FROM correspondence_groups WHERE NOT is_active)
 THEN RAISE EXCEPTION 'Cannot downgrade a database with correspondence service history'; END IF;
END $$;
--;;
ALTER TABLE donor_audit_changes DROP CONSTRAINT donor_audit_changes_field_name_check;
--;;
ALTER TABLE donor_audit_changes ADD CONSTRAINT donor_audit_changes_field_name_check CHECK (field_name IN ('entity_type', 'name', 'first_name', 'street', 'postal_code', 'city', 'province', 'is_active'));
--;;
ALTER TABLE donor_audit_events DROP CONSTRAINT donor_audit_events_action_check;
--;;
ALTER TABLE donor_audit_events ADD CONSTRAINT donor_audit_events_action_check CHECK (action IN ('create', 'update', 'archive', 'merge'));
--;;
ALTER TABLE correspondence_groups DROP COLUMN is_active;
