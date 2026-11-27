-- Made-up test data.
INSERT INTO cases (reference, requester, title) VALUES
    ('CBL-TEST-001', 'UNIC', 'Example case: seized laptop'),
    ('CBL-TEST-002', 'PGJ',  'Example case: mobile phone')
ON CONFLICT (reference) DO NOTHING;

INSERT INTO case_assignments (case_id, username, assigned_by)
SELECT id, 'charlie', 'bob' FROM cases WHERE reference = 'CBL-TEST-001'
ON CONFLICT (case_id, username) DO NOTHING;

-- the hash is that of an empty file
INSERT INTO evidence (case_id, description, sha256, acquired_by)
SELECT id, 'Example disk image',
       'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855', 'charlie'
FROM cases WHERE reference = 'CBL-TEST-001'
ON CONFLICT (case_id, sha256) DO NOTHING;
