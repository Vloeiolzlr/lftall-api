-- 지원서 질문 (#102) — 구글 폼 대신 공고마다 구단이 만든 질문에 답해서 지원
-- 무중단 배포라 칸 · 표 추가만 (옛 서버가 같은 DB 를 써도 문제 없게)

-- 공고의 질문 목록 (ApplyQuestions.Question[]). 빈 배열 = 질문 없음 (지금처럼 메시지만)
ALTER TABLE postings ADD COLUMN questions jsonb NOT NULL DEFAULT '[]';

-- 지원할 때 낸 답 (질문 글 사본 포함, ApplyQuestions.StoredAnswer[]). null = 질문 없는 공고였거나 지움
-- consented_at = "구단에 답변 제공" 동의 시각. answers_purged_at = 보관 기간이 지나 답을 지운 시각
ALTER TABLE applications ADD COLUMN answers jsonb;
ALTER TABLE applications ADD COLUMN consented_at timestamptz;
ALTER TABLE applications ADD COLUMN answers_purged_at timestamptz;

-- 지원서 파일 답 (티어 캡처 등) — 비공개, 그 공고 구단과 올린 본인만
ALTER TABLE uploads DROP CONSTRAINT uploads_purpose_check;
ALTER TABLE uploads ADD CONSTRAINT uploads_purpose_check CHECK (purpose IN (
    'AVATAR', 'HIGHLIGHT', 'ORG_LOGO', 'VERIFY_DOC',
    'POSTING_IMAGE', 'RECRUIT_IMAGE', 'BANNER', 'WAR_SHOT', 'APPLY_FILE'));
ALTER TABLE uploads ADD CONSTRAINT uploads_apply_file_private CHECK (purpose <> 'APPLY_FILE' OR is_private);
