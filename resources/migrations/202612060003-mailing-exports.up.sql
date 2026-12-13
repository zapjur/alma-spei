CREATE TABLE mailing_exports (
 id uuid PRIMARY KEY,
 created_by uuid NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
 created_at timestamptz NOT NULL DEFAULT now(),
 format text NOT NULL CHECK (format IN ('csv', 'xlsx')),
 row_count bigint NOT NULL CHECK (row_count >= 0),
 filter_schema_version smallint NOT NULL CHECK (filter_schema_version > 0),
 filter_snapshot jsonb NOT NULL CHECK (jsonb_typeof(filter_snapshot) = 'object' AND octet_length(filter_snapshot::text) <= 4096)
);
--;;
CREATE INDEX mailing_exports_created_at_id ON mailing_exports (created_at DESC, id DESC);
--;;
GRANT SELECT, INSERT ON mailing_exports TO alma_spei_app;
