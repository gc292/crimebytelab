-- Made-up test accounts. '!' is not a valid hash, so nobody can log in with
-- them until the auth server defines the hashing scheme and sets real hashes.
INSERT INTO employees (username, full_name, password_hash, role) VALUES
    ('alice',   'Alice Example',   '!', 'admin'),
    ('bob',     'Bob Example',     '!', 'manager'),
    ('charlie', 'Charlie Example', '!', 'examiner')
ON CONFLICT (username) DO NOTHING;
