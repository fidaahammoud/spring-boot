-- Business constraints, enforced by the database as a last line of defence (the API validates first).
-- Account numbers identify an account: they must be unique. (Fails if duplicates already exist:
-- find them with  SELECT number, count(*) FROM account GROUP BY number HAVING count(*) > 1.)
ALTER TABLE account ADD CONSTRAINT uk_account_number UNIQUE (number);

-- NOT VALID: checked for every new or updated row, without failing on rows written before this
-- migration. Run "ALTER TABLE account VALIDATE CONSTRAINT <name>" once old rows are known to be clean.
ALTER TABLE account ADD CONSTRAINT ck_account_balance_not_negative CHECK (balance >= 0) NOT VALID;
ALTER TABLE account ADD CONSTRAINT ck_account_number_present CHECK (number IS NOT NULL) NOT VALID;
ALTER TABLE account ADD CONSTRAINT ck_account_customer_present CHECK (customer_id IS NOT NULL) NOT VALID;
