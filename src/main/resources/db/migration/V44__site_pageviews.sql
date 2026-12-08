-- 방문 흐름 (#173, 2026-12-08 결정): 어느 화면으로 들어와 어느 화면에서 나가는지.
-- 쿠키 · IP · 브라우저 정보 원문 없음. tab = 브라우저 탭마다 무작위 id (sessionStorage, 탭 닫으면 사라짐)
-- 같은 tab 이라도 30분 넘게 조용하면 새 방문으로 봄 (집계할 때 계산)
-- path 는 정리된 경로 (/players/:id, /en 접두어 없음), 쿼리 문자열 없음
CREATE TABLE site_pageviews (
    id        bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    at        timestamptz NOT NULL DEFAULT now(),
    tab       uuid        NOT NULL,
    seq       int         NOT NULL,          -- 탭 안에서 몇 번째 (웹이 1부터 셈)
    path      text        NOT NULL,
    event     text,                          -- NULL = 화면 열기, SIGNUP_DONE · APPLY_OPEN · APPLY_DONE
    ref_host  text,                          -- 들어온 곳 도메인 (google.com 등), 사이트 안 이동이면 NULL
    locale    text        NOT NULL,          -- ko · en
    logged_in boolean     NOT NULL
);

CREATE INDEX site_pageviews_at ON site_pageviews (at);
CREATE INDEX site_pageviews_tab_at ON site_pageviews (tab, at);

-- 90일 지난 원본은 VisitPurgeJob 이 여기로 합쳐 두고 지움. day = 한국 날짜 (대시보드와 같음)
CREATE TABLE site_page_daily (
    day       date    NOT NULL,
    path      text    NOT NULL,
    locale    text    NOT NULL,
    logged_in boolean NOT NULL,
    views     int     NOT NULL,   -- 화면 열기 수
    entries   int     NOT NULL,   -- 이 화면으로 들어온 방문 수
    exits     int     NOT NULL,   -- 이 화면에서 나간 방문 수
    bounces   int     NOT NULL,   -- 이 화면 하나만 보고 나간 방문 수
    PRIMARY KEY (day, path, locale, logged_in)
);
