-- V8: 선수 프로필 (2단계-3, #9)
-- 프로필 줄은 가입할 때 만들어짐 (닉네임 · 대표 게임). 처음 저장하기 전까지 isNew = true.
ALTER TABLE player_profiles ADD COLUMN first_saved_at timestamptz;

-- 조회수만 오를 때는 updated_at(= 화면의 "최근 수정")을 바꾸지 않음
CREATE FUNCTION set_player_updated_at() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF (to_jsonb(NEW) - 'views' - 'updated_at') IS DISTINCT FROM (to_jsonb(OLD) - 'views' - 'updated_at') THEN
        NEW.updated_at := now();
    END IF;
    RETURN NEW;
END;
$$;

DROP TRIGGER trg_player_profiles_updated ON player_profiles;
CREATE TRIGGER trg_player_profiles_updated BEFORE UPDATE ON player_profiles
    FOR EACH ROW EXECUTE FUNCTION set_player_updated_at();
