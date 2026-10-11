-- V9: 공고 연락처 (2단계-4, #11)
-- 공고 폼이 공고마다 디스코드 · 이메일을 받음 (둘 중 하나는 필수). 상세 응답의 org.discord · org.email 로 내려가고,
-- 비로그인이면 응답에서 뺌 (BACKEND.md 4장).
ALTER TABLE postings
    ADD COLUMN contact_discord text,
    ADD COLUMN contact_email   text,
    ADD CONSTRAINT postings_contact_check CHECK (contact_discord IS NOT NULL OR contact_email IS NOT NULL);

-- 조회수만 오를 때는 updated_at 을 바꾸지 않음 (선수 프로필 V8 과 같은 방식)
CREATE FUNCTION set_posting_updated_at() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF (to_jsonb(NEW) - 'views' - 'updated_at') IS DISTINCT FROM (to_jsonb(OLD) - 'views' - 'updated_at') THEN
        NEW.updated_at := now();
    END IF;
    RETURN NEW;
END;
$$;

DROP TRIGGER trg_postings_updated ON postings;
CREATE TRIGGER trg_postings_updated BEFORE UPDATE ON postings
    FOR EACH ROW EXECUTE FUNCTION set_posting_updated_at();
