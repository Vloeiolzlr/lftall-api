-- V40: 회원 언어 (#161) — 서버가 만드는 사이트 알림 · 디스코드 DM · 이메일을 이 언어로 씀.
-- 가입할 때 화면 언어로 정하고, 로그인한 채 언어를 바꾸거나 설정에서 바꾸면 따라감. 기존 회원은 모두 ko

ALTER TABLE users ADD COLUMN locale text NOT NULL DEFAULT 'ko' CHECK (locale IN ('ko', 'en'));
