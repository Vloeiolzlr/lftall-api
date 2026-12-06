-- V39: 대회 글 조회수 (#156) — 목록 인기순(?sort=popular)용. 상세를 열면 +1 (등록자 본인은 안 셈, 공고 · 클랜 모집과 같은 방식)
-- 조회수만 바뀔 땐 updated_at 을 안 건드리게 트리거를 바꿈 (선수 프로필 V8 과 같은 방식)

ALTER TABLE tournaments ADD COLUMN views bigint NOT NULL DEFAULT 0;

CREATE FUNCTION set_tournament_updated_at() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF (to_jsonb(NEW) - 'views' - 'updated_at') IS DISTINCT FROM (to_jsonb(OLD) - 'views' - 'updated_at') THEN
        NEW.updated_at := now();
    END IF;
    RETURN NEW;
END;
$$;

DROP TRIGGER trg_tournaments_updated ON tournaments;
CREATE TRIGGER trg_tournaments_updated BEFORE UPDATE ON tournaments
    FOR EACH ROW EXECUTE FUNCTION set_tournament_updated_at();
