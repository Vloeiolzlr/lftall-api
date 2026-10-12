-- 4-8 신청함 (#31): 신청을 수락 · 거절한 사람
-- 보낸 신청이 수락되면 신청한 쪽에 "수락한 사람"의 디스코드를 보여 줌 (클랜 앞 신청은 클랜장 · 운영진 중 누가 했는지)
ALTER TABLE requests ADD COLUMN decided_by_user_id uuid REFERENCES users (id);
