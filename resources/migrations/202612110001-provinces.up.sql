DO $$
DECLARE
  canonical text[] := ARRAY['dolnośląskie','kujawsko-pomorskie','lubelskie','lubuskie',
    'łódzkie','małopolskie','mazowieckie','opolskie','podkarpackie','podlaskie',
    'pomorskie','śląskie','świętokrzyskie','warmińsko-mazurskie','wielkopolskie','zachodniopomorskie'];
  actor uuid := 'e14f9c4a-98d7-469a-8bb4-3461280ad026';
  r record;
  normalized text;
  event_id uuid;
BEGIN
  -- Do not include existing values or donor identifiers in migration errors.
  IF EXISTS (SELECT 1 FROM donors d WHERE d.province IS NOT NULL AND d.province <> ''
             AND NOT EXISTS (SELECT 1 FROM unnest(canonical) p
               WHERE translate(lower(d.province), 'ąćęłńóśźż', 'acelnoszz') =
                     translate(p, 'ąćęłńóśźż', 'acelnoszz'))) THEN
    RAISE EXCEPTION 'Province migration stopped: correct unrecognized donor provinces before retrying';
  END IF;

  IF EXISTS (SELECT 1 FROM donors d WHERE d.province IS NOT NULL AND NOT (d.province = ANY(canonical))) THEN
    IF EXISTS (SELECT 1 FROM users WHERE id = actor AND
               (username <> 'system.province-migration' OR active OR administrator)) THEN
      RAISE EXCEPTION 'Province migration service identity conflicts with an existing user';
    END IF;
    INSERT INTO users (id, username, display_name, active, administrator)
    VALUES (actor, 'system.province-migration', 'Automated province migration', false, false)
    ON CONFLICT (id) DO NOTHING;

    FOR r IN SELECT id, province FROM donors WHERE province IS NOT NULL AND NOT (province = ANY(canonical)) FOR UPDATE LOOP
      SELECT p INTO normalized FROM unnest(canonical) p
      WHERE translate(lower(r.province), 'ąćęłńóśźż', 'acelnoszz') = translate(p, 'ąćęłńóśźż', 'acelnoszz');
      event_id := gen_random_uuid();
      INSERT INTO donor_audit_events (id, actor_id, donor_id, action) VALUES (event_id, actor, r.id, 'update');
      INSERT INTO donor_audit_changes (event_id, field_name, before_value, after_value)
      VALUES (event_id, 'province', to_jsonb(r.province), COALESCE(to_jsonb(normalized), 'null'::jsonb));
      UPDATE donors SET province = normalized, version = version + 1, updated_at = now(), updated_by = actor WHERE id = r.id;
    END LOOP;
  END IF;
END $$;
--;;
ALTER TABLE donors ADD CONSTRAINT donors_province_valid CHECK (province IS NULL OR province IN
 ('dolnośląskie','kujawsko-pomorskie','lubelskie','lubuskie','łódzkie','małopolskie',
  'mazowieckie','opolskie','podkarpackie','podlaskie','pomorskie','śląskie',
  'świętokrzyskie','warmińsko-mazurskie','wielkopolskie','zachodniopomorskie'));
