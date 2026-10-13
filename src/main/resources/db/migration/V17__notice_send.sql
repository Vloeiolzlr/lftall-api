-- V17: 예약 공지의 알림 발송 대기 (6-7 배너 · 공지, #49)
-- 게시할 때 sendNow 를 골랐는데 시작 시각이 미래면, 시작 시각에 알림을 큐에 넣어야 함 (2026-10-13 결정).
-- sent_at(잠금)은 게시할 때 바로 채우고(= 보낼 시각), 실제로 큐에 넣으면 send_pending 을 끔.

ALTER TABLE notices ADD COLUMN send_pending boolean NOT NULL DEFAULT false;

ALTER TABLE notices ADD CONSTRAINT ck_notices_send_pending CHECK (NOT send_pending OR sent_at IS NOT NULL);
