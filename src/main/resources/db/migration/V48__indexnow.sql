-- IndexNow 알림 (#185, 2026-12-09) — 새로 생기거나 바뀐 공개 글 주소를 네이버 · Bing 에 알림
-- sent_until = 이 시각까지 바뀐 글은 이미 보냄. 다음 차례는 updated_at > sent_until 인 글만 (줄은 항상 하나)
-- 처음엔 1970 년이라 첫 차례에 공개 글 전부를 한 번 보냄
CREATE TABLE indexnow_state (
    id          smallint    PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    sent_until  timestamptz NOT NULL,
    last_sent   integer     NOT NULL DEFAULT 0,   -- 마지막 차례에 보낸 주소 수 (확인용)
    last_run_at timestamptz,
    last_error  text                              -- 마지막 실패 이유 (성공하면 비움)
);
INSERT INTO indexnow_state (id, sent_until) VALUES (1, '1970-01-01T00:00:00Z');
