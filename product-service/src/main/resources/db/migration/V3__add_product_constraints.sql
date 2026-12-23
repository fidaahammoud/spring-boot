-- Business constraints, enforced by the database as a last line of defence (the API validates first).
-- NOT VALID: checked for every new or updated row, without failing on rows written before this
-- migration. Run "ALTER TABLE product VALIDATE CONSTRAINT <name>" once old rows are known to be clean.
ALTER TABLE product ADD CONSTRAINT ck_product_name_present CHECK (name IS NOT NULL AND name <> '') NOT VALID;
ALTER TABLE product ADD CONSTRAINT ck_product_price_not_negative CHECK (price >= 0) NOT VALID;
