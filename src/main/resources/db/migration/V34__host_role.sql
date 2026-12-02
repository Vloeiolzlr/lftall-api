-- 주최자(HOST) 회원 종류 (#142, 2026-12-02 결정)
-- 대회를 여는 팀 · 단체 · 개인. 선수 프로필 · 구단 행은 없고, 이름은 users.display_name 에 둠
-- 공지 대상에도 HOST 추가 (ALL 은 HOST 포함)
-- 무중단 배포: 옛 서버에는 HOST 로 가입하는 길이 없어서(웹도 아직) 그대로 동작
ALTER TABLE users DROP CONSTRAINT users_role_check;
ALTER TABLE users ADD CONSTRAINT users_role_check
    CHECK (role IN ('PLAYER', 'ORG', 'HOST', 'ADMIN'));

ALTER TABLE notices DROP CONSTRAINT notices_audience_check;
ALTER TABLE notices ADD CONSTRAINT notices_audience_check
    CHECK (audience IN ('ALL', 'PLAYER', 'ORG', 'HOST'));
