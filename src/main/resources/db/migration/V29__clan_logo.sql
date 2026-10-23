-- 클랜 로고 (#118, 2026-10-23 결정: 모든 클랜, 클랜장 · 대신 만들기 관리자가 올림)
-- 무중단 배포라 칸 추가만 (옛 서버가 같은 DB 를 써도 문제 없게). null = 로고 없음 → 화면은 태그 · 게임 로고
ALTER TABLE clans ADD COLUMN logo_url text;

-- 업로드 용도에 CLAN_LOGO (공개 이미지)
ALTER TABLE uploads DROP CONSTRAINT uploads_purpose_check;
ALTER TABLE uploads ADD CONSTRAINT uploads_purpose_check CHECK (purpose IN (
    'AVATAR', 'HIGHLIGHT', 'ORG_LOGO', 'CLAN_LOGO', 'VERIFY_DOC',
    'POSTING_IMAGE', 'RECRUIT_IMAGE', 'BANNER', 'WAR_SHOT', 'APPLY_FILE'));
