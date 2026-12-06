-- Demo data: the 3 customers the application used to create in memory at startup
-- (ids 1-3, matching customer_id in account-service's demo accounts).
INSERT INTO customer (name, type) VALUES
    ('John Scott', 'NEW'),
    ('Adam Smith', 'REGULAR'),
    ('Jacob Ryan', 'VIP');
