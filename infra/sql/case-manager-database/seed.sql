-- Made-up test data. The user ids are those of the Auth server accounts
-- (bob is a manager, charlie an examiner). Keys and MACs are placeholders.
INSERT INTO cases (number, title, requester, wrapped_key, created_by) VALUES
    ('CBL-TEST-001', 'Example case: seized laptop', 'UNIC',
     decode(repeat('00', 40), 'hex'), '22222222-2222-4222-8222-222222222222'),
    ('CBL-TEST-002', 'Example case: mobile phone', 'PGJ',
     decode(repeat('00', 40), 'hex'), '22222222-2222-4222-8222-222222222222')
ON CONFLICT (number) DO NOTHING;

INSERT INTO case_assignments (case_id, user_id, case_role, assigned_by)
SELECT id, '33333333-3333-4333-8333-333333333333', 'examiner', '22222222-2222-4222-8222-222222222222'
FROM cases WHERE number = 'CBL-TEST-001'
ON CONFLICT (case_id, user_id) DO NOTHING;

-- the hash is that of an empty file
INSERT INTO evidence_items (case_id, ref, name, size_bytes, hash, mac, acquired_by)
SELECT id, 'test/empty.img', 'Example disk image', 0,
       decode('e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855', 'hex'),
       decode(repeat('00', 32), 'hex'),
       '33333333-3333-4333-8333-333333333333'
FROM cases WHERE number = 'CBL-TEST-001'
ON CONFLICT (ref) DO NOTHING;
