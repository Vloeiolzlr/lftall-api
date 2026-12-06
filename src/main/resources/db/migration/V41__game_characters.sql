-- V41: 게임별 캐릭터 목록 (#163) — 선수 프로필 「주요 요원 · 영웅 · 챔피언」을 이 목록에서 최대 3개 고름.
-- slug = 화면 · 요청에 쓰는 id ("kiriko", "kay-o", "monkeyking"). 이름은 ko · en 둘 다 (영어 화면용).
-- source: AUTO = 하루 1번 자동 갱신 (LoL Data Dragon · valorant-api.com · 오버워치 공식 영웅 페이지), ADMIN = 관리자가 추가.
-- deleted_at 이 있으면 목록에서 빠지고, 자동 갱신도 되살리지 않음 (관리자가 다시 추가하면 되살아남).

CREATE TABLE game_characters (
    game        text        NOT NULL CHECK (game IN ('OW2', 'VAL', 'LOL')),
    slug        text        NOT NULL CHECK (slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$' AND length(slug) <= 40),
    name_ko     text        NOT NULL CHECK (length(name_ko) BETWEEN 1 AND 30),
    name_en     text        NOT NULL CHECK (length(name_en) BETWEEN 1 AND 30),
    source      text        NOT NULL CHECK (source IN ('AUTO', 'ADMIN')),
    deleted_at  timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (game, slug)
);

-- 같은 게임 안에서 살아 있는 캐릭터끼리 한국어 이름이 겹치면 안 됨
CREATE UNIQUE INDEX uq_game_characters_name_ko ON game_characters (game, lower(name_ko)) WHERE deleted_at IS NULL;

-- 선수가 고른 캐릭터 slug (최대 3개, 프로필 게임의 목록). NULL = 예전 글(picks)을 아직 안 옮김, '{}' = 없음
ALTER TABLE player_profiles ADD COLUMN characters text[];
