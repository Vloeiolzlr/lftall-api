-- 새 공고 → 공식 디스코드 #새-공고 채널 (2026-10-21 결정: 구단 공고 전부).
-- discord_posted_at = 채널에 올린 시각. 비어 있는 모집 중 공고를 PostingAnnounceJob 이 1분마다 올림
ALTER TABLE postings ADD COLUMN discord_posted_at timestamptz;

-- 이 파일 전에 등록된 공고는 올리지 않음 (한꺼번에 몰려 올라가지 않게)
UPDATE postings SET discord_posted_at = created_at;

CREATE INDEX idx_postings_announce ON postings (created_at)
    WHERE discord_posted_at IS NULL AND status = 'OPEN' AND hidden_at IS NULL;
