-- A carried attempt uses the pin already named by its expected head. NULL means whole, including old attempts.
DO $$
BEGIN
IF NOT EXISTS (SELECT 1 FROM ch_schema_migrations WHERE version=62) THEN
ALTER TABLE ch_pieces_preparation
  ADD COLUMN carry_parent_pin text,
  ADD CHECK (carry_parent_pin IS NULL OR (incarnation IS NOT NULL AND expected_version IS NOT NULL
    AND expected_pin IS NOT NULL AND carry_parent_pin=expected_pin));
END IF;
END;
$$;
INSERT INTO ch_schema_migrations VALUES(62) ON CONFLICT DO NOTHING;
