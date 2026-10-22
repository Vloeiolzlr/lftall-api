-- 사이트 공지 → 공식 디스코드 #📣-공지 채널 (2026-10-22 결정: 게시하는 공지 전부, 수정은 다시 안 올림, @everyone 없음).
-- discord_posted_at = 채널에 올린 시각. 비어 있는 게시 중 공지를 NoticeAnnounceJob 이 1분마다 올림
ALTER TABLE notices ADD COLUMN discord_posted_at timestamptz;

-- 이 파일 전에 게시된 공지는 올리지 않음 (한꺼번에 몰려 올라가지 않게)
UPDATE notices SET discord_posted_at = coalesce(published_at, now()) WHERE status IN ('PUBLISHED', 'ENDED');
