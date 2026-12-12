-- 선수 랭크 점수 · 랭크 서버 (#187, 2026-12-12) — 같은 티어라도 점수 · 서버에 따라 실력 차이가 커서
-- rank_points: 발로란트 불멸 · 레디언트 RR, 롤 마스터 이상 LP 만 (다른 티어면 저장할 때 비움)
-- rank_server: 발로란트 KR · AP, 롤 KR · OTHER (오버워치는 서버가 하나라 없음). region(활동 지역)과는 따로
ALTER TABLE player_profiles
    ADD COLUMN rank_points int  CHECK (rank_points BETWEEN 0 AND 9999),
    ADD COLUMN rank_server text CHECK (rank_server IN ('KR', 'AP', 'OTHER'));
