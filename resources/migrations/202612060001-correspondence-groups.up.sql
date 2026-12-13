CREATE TABLE correspondence_groups (
 id uuid PRIMARY KEY,
 mailing_header text NOT NULL CHECK (length(btrim(mailing_header)) > 0),
 primary_donor_id uuid NOT NULL REFERENCES donors(id) ON DELETE RESTRICT,
 version bigint NOT NULL DEFAULT 1 CHECK (version > 0),
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now(),
 created_by uuid NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
 updated_by uuid NOT NULL REFERENCES users(id) ON DELETE RESTRICT
);
--;;
CREATE TABLE correspondence_group_members (
 group_id uuid NOT NULL REFERENCES correspondence_groups(id) ON DELETE RESTRICT,
 donor_id uuid NOT NULL REFERENCES donors(id) ON DELETE RESTRICT,
 is_active boolean NOT NULL DEFAULT true,
 PRIMARY KEY (group_id, donor_id)
);
--;;
CREATE UNIQUE INDEX correspondence_group_members_active_donor ON correspondence_group_members (donor_id) WHERE is_active;
--;;
GRANT SELECT, INSERT, UPDATE ON correspondence_groups, correspondence_group_members TO alma_spei_app;
