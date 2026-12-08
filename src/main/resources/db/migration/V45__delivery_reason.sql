-- 관리자 알림 발송 기록 (#179, 2026-12-09 결정)
-- DM · 이메일을 안 보낸 경우도 SKIPPED 줄로 남기고 이유를 코드로 적음 (관리자 화면에서 "왜 안 갔지?" 확인).
--   SWITCH_OFF = 회원이 그 알림의 스위치를 끔, NO_DISCORD = 디스코드 미연결 (보낼 때 해제된 것 포함),
--   INACTIVE = 정지 · 탈퇴 대기 회원, NO_EMAIL = 보낼 이메일 없음
-- 실패(FAILED) 이유는 지금처럼 last_error 에 원문. 보관은 지금처럼 90일 (PartitionJob)
ALTER TABLE notification_deliveries
    ADD COLUMN reason text CHECK (reason IN ('SWITCH_OFF', 'NO_DISCORD', 'INACTIVE', 'NO_EMAIL'));

UPDATE notification_deliveries SET reason = 'NO_DISCORD' WHERE status = 'SKIPPED' AND last_error = '디스코드 미연결';
UPDATE notification_deliveries SET reason = 'NO_EMAIL'   WHERE status = 'SKIPPED' AND last_error = '보낼 이메일 없음';

-- 알림 하나의 DM · 이메일 줄 찾기는 기존 UNIQUE (notification_id, channel) 인덱스를 씀
