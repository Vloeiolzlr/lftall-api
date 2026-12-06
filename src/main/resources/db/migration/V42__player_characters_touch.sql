-- V42: 예전 글(picks) → characters 로 옮길 때 (#163) 선수의 "최근 수정"(updated_at)이 바뀌지 않게.
-- characters 가 NULL(아직 안 옮김)에서 처음 채워지기만 할 때는 조회수처럼 무시. 선수가 직접 고쳐 저장하면 그대로 바뀜

CREATE OR REPLACE FUNCTION set_player_updated_at() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF (to_jsonb(NEW) - 'views' - 'updated_at' - 'characters') IS DISTINCT FROM (to_jsonb(OLD) - 'views' - 'updated_at' - 'characters')
       OR (OLD.characters IS NOT NULL AND NEW.characters IS DISTINCT FROM OLD.characters) THEN
        NEW.updated_at := now();
    END IF;
    RETURN NEW;
END;
$$;
