-- 미가입 팀 공고 대신 올리기 (#110, 2026-10-22 결정 /proxy-posting 1~7 모두 A)
-- 운영자가 가입 안 한 팀의 구단 · 공고를 대신 만듦 → 지원은 팀의 원래 링크(구글폼 · 디스코드 · 메일)로.
-- 무중단 배포라 칸 추가 · 제약 넓히기만 (옛 서버가 같은 DB 를 써도 문제 없게)

-- 대신 만든 구단 = 주인(구단 계정)이 없음. 넘겨주면 공고를 가입한 구단으로 옮기고 이 줄은 지움
ALTER TABLE orgs ALTER COLUMN owner_user_id DROP NOT NULL;
ALTER TABLE orgs ADD COLUMN managed boolean NOT NULL DEFAULT false;
ALTER TABLE orgs ADD CONSTRAINT orgs_managed_owner_check CHECK (managed = (owner_user_id IS NULL));

-- external_apply_url = "지원하러 가기" 주소 (https · mailto), source_url = 팀이 올린 원문 (X · 디코 글),
-- permission_note = 허락받은 곳 · 날짜 메모 (관리자만 봄). 셋 다 대신 올린 공고에만 씀
ALTER TABLE postings ADD COLUMN external_apply_url text;
ALTER TABLE postings ADD COLUMN source_url text;
ALTER TABLE postings ADD COLUMN permission_note text;

-- 대신 올린 공고는 연락처 대신 지원 링크만 있어도 됨
ALTER TABLE postings DROP CONSTRAINT postings_contact_check;
ALTER TABLE postings ADD CONSTRAINT postings_contact_check
    CHECK (contact_discord IS NOT NULL OR contact_email IS NOT NULL OR external_apply_url IS NOT NULL);
