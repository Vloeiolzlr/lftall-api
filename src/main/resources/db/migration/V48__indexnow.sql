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

-- 클랜원 모집 글: 조회수만 오를 때는 updated_at 을 안 바꿈 (공고 V9 · 대회 V39 와 같은 방식).
-- 안 그러면 누가 글을 열 때마다 "바뀐 글"로 잡혀서 IndexNow 로 계속 다시 보냄
CREATE FUNCTION set_recruit_updated_at() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF (to_jsonb(NEW) - 'views' - 'updated_at') IS DISTINCT FROM (to_jsonb(OLD) - 'views' - 'updated_at') THEN
        NEW.updated_at := now();
    END IF;
    RETURN NEW;
END;
$$;

DROP TRIGGER trg_clan_recruits_updated ON clan_recruits;
CREATE TRIGGER trg_clan_recruits_updated BEFORE UPDATE ON clan_recruits
    FOR EACH ROW EXECUTE FUNCTION set_recruit_updated_at();
