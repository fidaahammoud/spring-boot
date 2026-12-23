-- Business constraints, enforced by the database as a last line of defence (the API validates first).
-- NOT VALID: checked for every new or updated row, without failing on rows written before this
-- migration. Run "ALTER TABLE customer VALIDATE CONSTRAINT <name>" once old rows are known to be clean.
ALTER TABLE customer ADD CONSTRAINT ck_customer_name_present CHECK (name IS NOT NULL AND name <> '') NOT VALID;
ALTER TABLE customer ADD CONSTRAINT ck_customer_type_present CHECK (type IS NOT NULL) NOT VALID;
