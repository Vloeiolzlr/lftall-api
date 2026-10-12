-- 4-6 클랜대전 일정 변경 · 취소 · 노쇼 (#27): 받은 신청의 답 기한
-- 역제안하면 답 기한이 다시 48시간(또는 새 경기 시각까지)으로 바뀌어서 created_at 으로는 계산할 수 없음
ALTER TABLE clan_wars ADD COLUMN proposal_until timestamptz;

-- 이미 있는 받은 신청은 만든 시각 + 48시간
UPDATE clan_wars SET proposal_until = created_at + interval '48 hours' WHERE state = 'PROPOSED';

-- 답할 시간이 지난 받은 신청을 찾는 예약 작업
CREATE INDEX idx_clan_wars_proposal ON clan_wars (proposal_until) WHERE state = 'PROPOSED';
