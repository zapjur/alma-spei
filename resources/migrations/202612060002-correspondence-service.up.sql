ALTER TABLE correspondence_groups ADD COLUMN is_active boolean NOT NULL DEFAULT true;
--;;
ALTER TABLE donor_audit_events DROP CONSTRAINT donor_audit_events_action_check;
--;;
ALTER TABLE donor_audit_events ADD CONSTRAINT donor_audit_events_action_check CHECK (action IN ('create', 'update', 'archive', 'merge', 'correspondence'));
--;;
ALTER TABLE donor_audit_changes DROP CONSTRAINT donor_audit_changes_field_name_check;
--;;
ALTER TABLE donor_audit_changes ADD CONSTRAINT donor_audit_changes_field_name_check CHECK (field_name IN ('entity_type', 'name', 'first_name', 'street', 'postal_code', 'city', 'province', 'is_active', 'correspondence_group'));
