-- 미가입 클랜 모집 글 대신 올리기 (#112, 2026-10-22 결정 /clan-proxy 1~8 모두 A)
-- 운영자가 가입 안 한 클랜 · 모집 글을 대신 만듦 → 가입은 클랜의 원래 링크(디스코드 · 카카오톡 오픈채팅)로.
-- 무중단 배포라 칸 추가 · 제약 넓히기만 (옛 서버가 같은 DB 를 써도 문제 없게)

-- 대신 만든 클랜 = 클랜장 없음 · 디스코드 봇 확인 없음 (APPROVED 로 바로 보이지만 인증 표시는 없음).
-- external_join_url = "가입하러 가기" 주소. 넘겨주면 모집 글을 가입한 클랜으로 옮기고 이 줄은 지움
ALTER TABLE clans ALTER COLUMN leader_user_id DROP NOT NULL;
ALTER TABLE clans ALTER COLUMN discord_server_id DROP NOT NULL;
ALTER TABLE clans ADD COLUMN managed boolean NOT NULL DEFAULT false;
ALTER TABLE clans ADD COLUMN external_join_url text;
ALTER TABLE clans ADD CONSTRAINT clans_managed_leader_check CHECK (managed = (leader_user_id IS NULL));
ALTER TABLE clans ADD CONSTRAINT clans_discord_server_check CHECK (managed OR discord_server_id IS NOT NULL);

-- 대신 만든 클랜은 태그 · 디스코드 서버를 찜하지 않음 (진짜 클랜이 같은 태그로 가입할 수 있게)
DROP INDEX uq_clans_tag;
CREATE UNIQUE INDEX uq_clans_tag ON clans (tag)
    WHERE status IN ('PENDING', 'APPROVED') AND NOT managed;
DROP INDEX uq_clans_discord;
CREATE UNIQUE INDEX uq_clans_discord ON clans (discord_server_id)
    WHERE status IN ('PENDING', 'APPROVED') AND NOT managed;

-- 대신 만든 클랜의 게임 팀 = MANAGED (팀장 · 명단 · 레이팅 없음). ACTIVE 만 보는 랭킹 · 클랜대전 · 대전 게시판에서 자동으로 빠짐
ALTER TABLE clan_teams ALTER COLUMN lead_user_id DROP NOT NULL;
ALTER TABLE clan_teams DROP CONSTRAINT clan_teams_status_check;
ALTER TABLE clan_teams ADD CONSTRAINT clan_teams_status_check CHECK (status IN ('PENDING', 'ACTIVE', 'MANAGED'));
ALTER TABLE clan_teams ADD CONSTRAINT clan_teams_managed_lead_check CHECK ((status = 'MANAGED') = (lead_user_id IS NULL));

-- 대신 올린 모집 글 = 작성자 없음. source_url = 클랜이 올린 원문 (디코 · X 글), permission_note = 허락받은 곳 · 날짜 (관리자만 봄)
ALTER TABLE clan_recruits ALTER COLUMN author_user_id DROP NOT NULL;
ALTER TABLE clan_recruits ADD COLUMN source_url text;
ALTER TABLE clan_recruits ADD COLUMN permission_note text;

-- 처리 기록 바로가기에 "대신 올리기" 화면 (/admin/managed) 추가
ALTER TABLE audit_log DROP CONSTRAINT audit_log_link_check;
ALTER TABLE audit_log ADD CONSTRAINT audit_log_link_check
    CHECK (link IN ('verify', 'reports', 'members', 'postings', 'banners', 'notices', 'admins', 'managed'));
