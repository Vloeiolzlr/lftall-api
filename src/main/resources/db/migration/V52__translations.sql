-- AI 번역 (#199, 2026-12-15 결정). 회원 글을 영어로 번역해 저장해 두고 /en 화면에서 보여 줌.
-- 대상: 구단 공고 (글쓴이가 켤 때만) · 선수/스태프 프로필 소개 (자동) · 구단 소개 (번역 켠 공고가 있을 때)
-- 클랜 · 대회 · 공지는 번역 안 함. Redis 없이 PG 표로 줄 세우기.

-- 공고 글쓴이가 「해외 지원자도 받기 (영어 번역)」를 켰는지
ALTER TABLE postings ADD COLUMN translate_en boolean NOT NULL DEFAULT false;

-- 번역본: 대상 하나 · 언어 하나에 한 줄.
-- texts  = { "칸 이름": "번역문" }   예) { "title": "...", "sections.0.body": "<p>...</p>" }
-- hashes = { "칸 이름": "원문 SHA-256" } → 원문이 같은 칸은 다시 번역 안 함
CREATE TABLE content_translations (
    target_type text        NOT NULL CHECK (target_type IN ('POSTING', 'PLAYER', 'ORG')),
    target_id   uuid        NOT NULL,
    lang        text        NOT NULL CHECK (lang IN ('en')),
    texts       jsonb       NOT NULL DEFAULT '{}',
    hashes      jsonb       NOT NULL DEFAULT '{}',
    model       text        NOT NULL,
    updated_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (target_type, target_id, lang)
);

-- 번역할 줄. 글을 저장하면 넣고, 예약 작업이 꺼내 번역한 뒤 지움.
-- 같은 대상은 한 줄만 (다시 저장하면 queued_at 만 새로)
CREATE TABLE translation_queue (
    target_type text        NOT NULL CHECK (target_type IN ('POSTING', 'PLAYER', 'ORG')),
    target_id   uuid        NOT NULL,
    queued_at   timestamptz NOT NULL DEFAULT now(),
    attempts    int         NOT NULL DEFAULT 0,
    next_try_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (target_type, target_id)
);
CREATE INDEX idx_translation_queue_next ON translation_queue (next_try_at);

-- 달마다 쓴 양 (UTC 달). 월 상한을 넘으면 그달은 번역을 멈춤
CREATE TABLE translation_usage (
    month         date        PRIMARY KEY,                    -- 그달 1일
    input_tokens  bigint      NOT NULL DEFAULT 0,
    output_tokens bigint      NOT NULL DEFAULT 0,
    cost_micros   bigint      NOT NULL DEFAULT 0,             -- 달러 × 1,000,000
    chars         bigint      NOT NULL DEFAULT 0,             -- 보낸 원문 글자 수
    capped_at     timestamptz,                                -- 상한에 걸린 때 (알림 한 번만)
    updated_at    timestamptz NOT NULL DEFAULT now()
);
