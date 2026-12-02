-- 대회 게시판 (#146, 2026-12-02 결정)
-- 로그인한 회원 누구나 올리고 관리자가 원문 링크를 확인해 승인하면 공개. 사이트 안 참가 신청은 없음
-- badge: 올릴 때 HOST 면 'HOST'(주최자 등록), 아니면 'REPORT'(제보, 관리자 글 포함) — 나중에 역할이 바뀌어도 그대로
-- 글은 등록자가 탈퇴해도 남음 (회원 줄은 지우지 않고 개인정보만 비움)
-- 무중단 배포: 새 표 · 새 업로드 용도 추가만이라 옛 서버는 그대로 동작
CREATE TABLE tournaments (
    id                uuid        PRIMARY KEY DEFAULT uuidv7(),   -- = tournamentId
    user_id           uuid        NOT NULL REFERENCES users (id), -- 등록자
    badge             text        NOT NULL CHECK (badge IN ('HOST', 'REPORT')),
    title             text        NOT NULL,                       -- 100자
    game              text        NOT NULL CHECK (game IN ('OW2', 'VAL', 'LOL', 'ETC')),
    game_name         text,                                       -- ETC 일 때만 (30자)
    host_name         text        NOT NULL,                       -- 주최 (50자)
    source_url        text        NOT NULL,                       -- 원문 링크 (https)
    signup_url        text,                                       -- 참가 신청 링크 (https, 없으면 원문으로)
    signup_ends_at    timestamptz NOT NULL,                       -- 신청 마감 → 지나면 "마감"
    starts_at         timestamptz,
    ends_at           timestamptz,
    prize             text,                                       -- 100자
    conditions        text,                                       -- 200자
    body              text        NOT NULL DEFAULT '',            -- 리치 텍스트
    poster_url        text,                                       -- 포스터 1장 (UnusedUploadPurgeJob USED_IN)
    status            text        NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED')),
    reject_reason     text,
    reviewed_at       timestamptz,
    edited_at         timestamptz,                                -- 승인 뒤 등록자가 고침 → 관리자 "수정됨" (확인하면 null)
    first_approved_at timestamptz,                                -- 처음 승인된 때 (디스코드 공지 기준)
    discord_posted_at timestamptz,
    canceled_at       timestamptz,                                -- 등록자 "대회 취소"
    hidden_at         timestamptz,                                -- 관리자 숨김
    hidden_reason     text,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    CHECK ((game = 'ETC') = (game_name IS NOT NULL)),
    CHECK (status <> 'REJECTED' OR reject_reason IS NOT NULL)
) WITH (fillfactor = 85);

CREATE TRIGGER trg_tournaments_updated BEFORE UPDATE ON tournaments
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- 공개 목록: 승인 · 안 숨김, 신청 마감 순 (모집 중 먼저, 마감은 뒤)
CREATE INDEX idx_tournaments_list ON tournaments (signup_ends_at)
    WHERE status = 'APPROVED' AND hidden_at IS NULL;
-- 내 대회 · 하루 10건 제한 · 역할 변경 활동 검사
CREATE INDEX idx_tournaments_user ON tournaments (user_id, created_at DESC);
-- 관리자 목록 (?status=) · 사이드바 배지 (승인 대기 + 수정됨)
CREATE INDEX idx_tournaments_status ON tournaments (status, created_at DESC);
CREATE INDEX idx_tournaments_edited ON tournaments (edited_at) WHERE edited_at IS NOT NULL;
-- 디스코드 #새-대회 공지 대기
CREATE INDEX idx_tournaments_discord ON tournaments (first_approved_at)
    WHERE discord_posted_at IS NULL AND first_approved_at IS NOT NULL;

-- 업로드 용도에 TOURNAMENT_POSTER (공개 이미지)
ALTER TABLE uploads DROP CONSTRAINT uploads_purpose_check;
ALTER TABLE uploads ADD CONSTRAINT uploads_purpose_check CHECK (purpose IN (
    'AVATAR', 'HIGHLIGHT', 'ORG_LOGO', 'CLAN_LOGO', 'VERIFY_DOC',
    'POSTING_IMAGE', 'RECRUIT_IMAGE', 'BANNER', 'WAR_SHOT', 'APPLY_FILE', 'TOURNAMENT_POSTER'));

-- 처리 기록 바로가기에 대회 관리 화면 (/admin/tournaments) 추가
ALTER TABLE audit_log DROP CONSTRAINT audit_log_link_check;
ALTER TABLE audit_log ADD CONSTRAINT audit_log_link_check
    CHECK (link IN ('verify', 'reports', 'members', 'postings', 'banners', 'notices', 'admins', 'managed',
                    'tournaments'));
