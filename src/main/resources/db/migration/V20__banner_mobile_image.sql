-- V20: 띠 · 목록 배너 모바일 이미지 (7-15-6, #78)
-- 640px 미만 화면에서 쓰는 3:1 이미지 (900×300 권장). '' = 없음 → 화면이 PC 이미지를 잘리지 않게 줄여 보여 줌.
-- 히어로(4:3)는 모바일 이미지를 쓰지 않음 — 서버가 hero 에 넣으면 400 으로 막음.

ALTER TABLE banners ADD COLUMN mobile_image_url text NOT NULL DEFAULT '';
