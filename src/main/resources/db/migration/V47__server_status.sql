-- 관리자 서버 상태 페이지 (#183, 2026-12-09 결정)
-- 요청 수는 앱이 메모리에서 세다가 1시간마다 한 줄씩 더함 (서버가 2대여도 같은 시각 줄에 더해짐). 30일 지나면 삭제

-- 시간별 전체 요청 · 4xx · 5xx (hour_at = 그 시간의 시작, UTC)
CREATE TABLE traffic_hourly (
    hour_at       timestamptz PRIMARY KEY,
    requests      bigint NOT NULL DEFAULT 0,
    client_errors bigint NOT NULL DEFAULT 0,
    server_errors bigint NOT NULL DEFAULT 0
);

-- 시간별 API 하나당 요청 수 · 걸린 시간 (느린 API 찾기용). route = 주소 모양 (예: /api/postings/{id}), 못 찾은 주소는 UNMATCHED
CREATE TABLE traffic_route_hourly (
    hour_at       timestamptz NOT NULL,
    method        text NOT NULL,
    route         text NOT NULL,
    requests      bigint NOT NULL DEFAULT 0,
    server_errors bigint NOT NULL DEFAULT 0,
    total_ms      bigint NOT NULL DEFAULT 0,
    max_ms        bigint NOT NULL DEFAULT 0,
    PRIMARY KEY (hour_at, method, route)
);

-- 바깥 서비스 사용량 (1시간마다 가져옴). source = LIGHTSAIL · R2, data = 가져온 값 (JSON)
CREATE TABLE external_usage (
    source     text PRIMARY KEY,
    data       jsonb,
    fetched_at timestamptz,            -- 마지막으로 성공한 시각
    error      text,                   -- 마지막 실패 이유 (성공하면 비움)
    failed_at  timestamptz
);

-- Lightsail 하루 전송량 (Lightsail 은 지표를 2주만 보관 → 우리가 날짜별로 모아서 이번 달 합계를 냄). 400일 지나면 삭제
CREATE TABLE lightsail_transfer_daily (
    day        date PRIMARY KEY,       -- UTC 날짜
    in_bytes   bigint NOT NULL,
    out_bytes  bigint NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now()
);
