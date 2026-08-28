INSERT INTO app_user (id, status)
VALUES ('018f0000-0000-7000-8000-000000000001', 'ACTIVE')
ON CONFLICT (id) DO NOTHING;

INSERT INTO organization (id, name, status)
VALUES ('018f0000-0000-7000-8000-000000000100', '宠它一生本地演示机构', 'ACTIVE')
ON CONFLICT (id) DO NOTHING;

INSERT INTO org_store (id, organization_id, name, status)
VALUES (
    '018f0000-0000-7000-8000-000000000101',
    '018f0000-0000-7000-8000-000000000100',
    '本地演示门店',
    'ACTIVE')
ON CONFLICT (id) DO NOTHING;

INSERT INTO org_staff (
    id, organization_id, store_id, username, display_name,
    password_hash, roles, require_totp, status)
VALUES (
    '018f0000-0000-7000-8000-000000000102',
    '018f0000-0000-7000-8000-000000000100',
    '018f0000-0000-7000-8000-000000000101',
    'admin',
    '本地管理员',
    'pbkdf2_sha256$210000$aXRzaGVhdmVuLWxvY2FsIQ==$zKbXBmdZhjk7aP3GGD1ax0GGjSMy/7d5IW+C3vGIrmQ=',
    'PLATFORM_ADMIN,ORG_ADMIN',
    false,
    'ACTIVE')
ON CONFLICT (id) DO NOTHING;
