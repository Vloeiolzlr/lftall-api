-- 대회 주관 · 후원 (#165). 주최(host_name)에 올린 사람 닉네임이 들어가던 문제 → 칸을 나눔
-- 기존 글은 주최 값 그대로, 주관 · 후원은 빈 값(NULL). 올린 사람 이름은 users.display_name 에서 읽음 (따로 저장 안 함)
ALTER TABLE tournaments
    ADD COLUMN organizer_name text,   -- 주관 (선택, 50자)
    ADD COLUMN sponsor_name   text;   -- 후원 (선택, 100자, 여럿이면 쉼표)
