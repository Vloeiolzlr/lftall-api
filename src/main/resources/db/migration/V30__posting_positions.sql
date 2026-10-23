-- 공고 여러 포지션 (#121, 2026-10-23 결정: 한 공고에서 탱커 · 딜러 · 힐러 같이 모집, 지원할 때 포지션 고름)
-- position 칸은 그대로 두고 첫 포지션을 계속 채움 (관리자 목록 · 알림 · 예전 화면이 읽음)
ALTER TABLE postings ADD COLUMN positions text[];
UPDATE postings SET positions = ARRAY[position];
ALTER TABLE postings ALTER COLUMN positions SET NOT NULL;

-- 무중단 배포: 옛 서버가 positions 없이 넣어도 [position] 으로 채움
CREATE FUNCTION fill_posting_positions() RETURNS trigger AS $$
BEGIN
    IF NEW.positions IS NULL OR cardinality(NEW.positions) = 0 THEN
        NEW.positions := ARRAY[NEW.position];
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_postings_positions BEFORE INSERT ON postings
    FOR EACH ROW EXECUTE FUNCTION fill_posting_positions();

-- 목록 ?position= · 맞는 공고: positions 중 하나라도 같으면
CREATE INDEX idx_postings_positions ON postings USING gin (positions)
    WHERE status = 'OPEN' AND hidden_at IS NULL;
