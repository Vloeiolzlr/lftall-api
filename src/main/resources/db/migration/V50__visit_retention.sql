-- 세션 시간 · 순 방문자 · 재방문률 (2026-12-14 결정).
-- visitor = sha256(서버 키 + 브라우저 익명 ID). 브라우저 ID 원문 · 쿠키 · IP 없음
-- 브라우저가 추적 거부(GPC/DNT)면 ID 를 안 보내서 NULL (방문 · 조회 수에는 들어가고 사람 수에서만 빠짐)
-- 원본(site_pageviews)과 같이 90일 뒤 지워짐 → 그 뒤로는 누구인지 이어 볼 수 없음
ALTER TABLE site_pageviews ADD COLUMN visitor bytea;

CREATE INDEX site_pageviews_visitor_at ON site_pageviews (visitor, at) WHERE visitor IS NOT NULL;

-- 서버 키 한 개 (처음 쓸 때 무작위로 만듦). DB 밖으로 안 나감
CREATE TABLE site_visitor_key (
    id  smallint PRIMARY KEY CHECK (id = 1),
    key bytea    NOT NULL
);

-- 지난 달 숫자 (원본이 지워져도 남김). month = 그 달 1일 (한국 날짜), 거르기 없이 전체
CREATE TABLE site_visitor_monthly (
    month        date   PRIMARY KEY,
    visitors     int    NOT NULL,   -- 순 방문자 (ID 있는 사람)
    returners    int    NOT NULL,   -- 그중 그 달 첫 방문 전에 온 적 있는 사람
    visits       int    NOT NULL,   -- 방문 수 (ID 없는 방문 포함)
    views        int    NOT NULL,   -- 화면 열기 수
    duration_sec bigint NOT NULL    -- 방문 시간 합 (초)
);
