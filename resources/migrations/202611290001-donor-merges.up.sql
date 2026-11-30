CREATE TABLE donor_merges (
 source_donor_id uuid PRIMARY KEY REFERENCES donors(id) ON DELETE RESTRICT,
 target_donor_id uuid NOT NULL REFERENCES donors(id) ON DELETE RESTRICT,
 source_event_id uuid NOT NULL UNIQUE REFERENCES donor_audit_events(id) ON DELETE RESTRICT,
 target_event_id uuid NOT NULL UNIQUE REFERENCES donor_audit_events(id) ON DELETE RESTRICT,
 CHECK (source_donor_id <> target_donor_id)
);
--;;
CREATE INDEX donor_merges_target ON donor_merges(target_donor_id);
--;;
CREATE TABLE donor_merge_payments (
 source_donor_id uuid NOT NULL REFERENCES donor_merges(source_donor_id) ON DELETE RESTRICT,
 donation_id uuid NOT NULL REFERENCES donations(id) ON DELETE RESTRICT,
 PRIMARY KEY (source_donor_id, donation_id)
);
--;;
CREATE INDEX donor_merge_payments_donation ON donor_merge_payments(donation_id);
--;;
GRANT SELECT, INSERT ON donor_merges, donor_merge_payments TO alma_spei_app;
--;;
GRANT UPDATE (donor_id, version) ON donations TO alma_spei_app;
