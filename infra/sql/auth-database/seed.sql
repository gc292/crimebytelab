-- Made-up test accounts. '!' is not a valid hash, so nobody can log in with
-- them until the auth server defines the hashing and sets real hashes.
-- The ids are fixed so that the case database seed can refer to them.
INSERT INTO users (id, username, display_name, password_hash, role) VALUES
    ('11111111-1111-4111-8111-111111111111', 'alice',   'Alice Example',   '!', 'admin'),
    ('22222222-2222-4222-8222-222222222222', 'bob',     'Bob Example',     '!', 'manager'),
    ('33333333-3333-4333-8333-333333333333', 'charlie', 'Charlie Example', '!', 'examiner')
ON CONFLICT (id) DO NOTHING;
