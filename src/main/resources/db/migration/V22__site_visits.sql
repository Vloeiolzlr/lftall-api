-- 관리자 대시보드 방문자 수 (#98, 2026-10-21 결정: 외부 분석 도구 없이 직접 셈).
-- IP 는 저장하지 않음. visitor = sha256(그날 무작위 값 + IP + 브라우저 정보) 만 저장하고,
-- 무작위 값은 다음 날 VisitPurgeJob 이 지움 → 지난 날 기록은 누구인지 되돌릴 수 없음.
-- day = 한국 날짜 (대시보드 하루 경계와 같음)
CREATE TABLE site_visit_salts (
    day  date  PRIMARY KEY,
    salt bytea NOT NULL
);

CREATE TABLE site_visits (
    day     date  NOT NULL,
    visitor bytea NOT NULL,
    views   int   NOT NULL DEFAULT 1,
    PRIMARY KEY (day, visitor)
);
