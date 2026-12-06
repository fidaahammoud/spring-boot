-- Demo data: the 9 accounts the application used to create in memory at startup.
-- Runs once; afterwards the data lives in the PostgreSQL volume.
INSERT INTO account (number, balance, customer_id) VALUES
    ('1234567890', 50000, 1),
    ('1234567891', 50000, 1),
    ('1234567892', 50000, 1),
    ('1234567893', 50000, 2),
    ('1234567894', 50000, 2),
    ('1234567895', 50000, 2),
    ('1234567896', 50000, 3),
    ('1234567897', 50000, 3),
    ('1234567898', 50000, 3);
