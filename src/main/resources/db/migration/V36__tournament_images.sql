-- 대회 글 이미지 여러 장 (#148, 2026-12-02 결정: 최대 3장 · 순서 있음 · 첫 장이 목록 대표)
-- images = ["https://…", …] 올린 순서대로. 상금 · 참가 조건은 편집기 서식(HTML)으로 바뀌지만 칸은 그대로 text
-- 무중단 배포라 칸 추가만: 옛 poster_url 은 남기고 첫 장을 같이 씀 (옛 서버가 잠깐 같이 돌아도 됨)

ALTER TABLE tournaments ADD COLUMN images jsonb NOT NULL DEFAULT '[]'
    CHECK (jsonb_typeof(images) = 'array' AND jsonb_array_length(images) <= 3);

-- 이미 올린 포스터는 첫 장으로
UPDATE tournaments SET images = jsonb_build_array(poster_url) WHERE poster_url IS NOT NULL;
