-- 클랜원 모집 글 사진 여러 장 (#114, 2026-10-23 결정: 최대 5장 · 장당 10MB)
-- images = [{ "url", "width", "height" }, …] 올린 순서대로. postings.sections 처럼 jsonb 한 칸
-- 무중단 배포라 칸 추가만: 옛 image_url · image_width · image_height 는 지우지 않고 이제 안 씀 (옛 서버가 잠깐 같이 돌아도 됨)

ALTER TABLE clan_recruits ADD COLUMN images jsonb NOT NULL DEFAULT '[]'
    CHECK (jsonb_typeof(images) = 'array' AND jsonb_array_length(images) <= 5);

-- 이미 올린 한 장은 첫 사진으로
UPDATE clan_recruits
SET images = jsonb_build_array(jsonb_build_object('url', image_url, 'width', image_width, 'height', image_height))
WHERE image_url IS NOT NULL;
