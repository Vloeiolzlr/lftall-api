-- V32: 선수 프로필 대신 등록 (#126)
-- 운영자가 선수 본인 허락을 받고 계정 없이 만든 프로필 = managed (회원 없음).
-- 선수가 가입하면 넘겨주기로 그 계정에 붙임 (playerId · 주소 그대로).
ALTER TABLE player_profiles ALTER COLUMN user_id DROP NOT NULL;

ALTER TABLE player_profiles
    ADD COLUMN managed         boolean NOT NULL DEFAULT false,
    ADD COLUMN contact         text    CHECK (char_length(contact) <= 200),          -- 연락 링크 · 아이디 (managed 만)
    ADD COLUMN permission_note text    CHECK (char_length(permission_note) <= 500),  -- 허락 메모 (관리자만 봄)
    ADD CONSTRAINT player_profiles_managed_check CHECK (managed = (user_id IS NULL)),
    ADD CONSTRAINT player_profiles_permission_check CHECK (NOT managed OR permission_note IS NOT NULL);

-- 닉네임은 회원 프로필끼리만 하나 (본인이 같은 닉네임으로 가입할 수 있게)
ALTER TABLE player_profiles DROP CONSTRAINT player_profiles_nickname_key;
CREATE UNIQUE INDEX uq_player_profiles_nickname ON player_profiles (nickname) WHERE NOT managed;

CREATE INDEX idx_players_managed ON player_profiles (created_at DESC) WHERE managed;
