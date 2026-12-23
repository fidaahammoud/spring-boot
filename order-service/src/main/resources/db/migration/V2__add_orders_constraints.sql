-- Business constraints, enforced by the database as a last line of defence (the API validates first).
-- NOT VALID: checked for every new or updated row, without failing on rows written before this
-- migration. Run "ALTER TABLE orders VALIDATE CONSTRAINT <name>" once old rows are known to be clean.
ALTER TABLE orders ADD CONSTRAINT ck_orders_price_not_negative CHECK (price >= 0) NOT VALID;
ALTER TABLE orders ADD CONSTRAINT ck_orders_customer_present CHECK (customer_id IS NOT NULL) NOT VALID;
-- An order that can be paid (ACCEPTED) or is being / has been paid knows its paying account.
ALTER TABLE orders ADD CONSTRAINT ck_orders_account_when_paid
    CHECK (status NOT IN ('ACCEPTED', 'PROCESSING', 'DONE') OR account_id IS NOT NULL) NOT VALID;

-- Loyalty discount: count of a customer's orders in a given status (countByCustomerIdAndStatus).
CREATE INDEX idx_orders_customer_id_status ON orders (customer_id, status);
DROP INDEX idx_orders_customer_id;
