-- 공고 고용 형태 '기타' + 직접 입력 (#132, 2026-11-11 결정)
-- 카드 · 목록 배지는 '기타' 만, 상세에서 employment_detail(최대 200자)을 보여줌
-- 무중단 배포: 옛 서버는 '기타' 를 안 쓰고 employment_detail 도 안 넣으니(null) 그대로 동작
ALTER TABLE postings DROP CONSTRAINT postings_employment_type_check;
ALTER TABLE postings ADD CONSTRAINT postings_employment_type_check
    CHECK (employment_type IN ('정규', '계약', '트라이아웃', '기타'));
ALTER TABLE postings ADD COLUMN employment_detail text;
