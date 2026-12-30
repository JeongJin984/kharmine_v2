-- 회원 계정에서 운영 권한을 뺀다 (ADR 0039). 회원은 회원 그룹(GROUP_MEMBERS)에만 속한다.
-- 운영 그룹에 있던 회원 계정은 회원으로 남고, 운영자는 운영자 계정을 새로 만든다(deploy.sh bootstrap-admin).
-- 권한이 바뀐 계정의 authorization_version을 올려 다음 요청부터 새 권한이 적용되게 한다.
UPDATE app_user
SET authorization_version = authorization_version + 1
WHERE id IN (
    SELECT user_id FROM (
        SELECT m.user_id
        FROM user_group_member m
        JOIN user_group g ON g.id = m.group_id
        WHERE g.code <> 'GROUP_MEMBERS'
    ) AS former_operators);

DELETE m FROM user_group_member m
JOIN user_group g ON g.id = m.group_id
WHERE g.code <> 'GROUP_MEMBERS';
