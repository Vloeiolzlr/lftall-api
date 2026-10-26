-- 공지 읽음 (#124, 2026-10-26 결정: 메뉴 "새 글 N" 을 브라우저가 아니라 계정 기준으로)
-- 공지사항을 마지막으로 연 시각. NULL = 아직 안 봄 (3일 이내 공지가 전부 새 글). 칸 추가만이라 옛 서버와 같이 돌아도 됨
ALTER TABLE users ADD COLUMN notices_seen_at timestamptz;
