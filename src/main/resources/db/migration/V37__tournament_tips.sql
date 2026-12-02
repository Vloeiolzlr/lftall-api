-- 대회 제보하기 (#150, 2026-12-02 결정)
-- 로그인한 회원 누구나 원문 링크만으로 제보 → 관리자가 보고 그 제보로 대회 글을 써서 공개 (USED) 하거나 닫음 (CLOSED, 사유 필수)
-- 회원이 대회 글을 직접 올리는 것도 그대로 됨. 같은 원문 링크의 공개 글이 있으면 승인 · 관리자 등록만 막음 (서비스에서 검사)
-- 무중단 배포: 새 표만 추가
CREATE TABLE tournament_tips (
    id            uuid        PRIMARY KEY DEFAULT uuidv7(),          -- = tipId
    user_id       uuid        NOT NULL REFERENCES users (id),        -- 제보한 회원
    source_url    text        NOT NULL,                              -- 원문 링크 (https, 500자)
    game          text        CHECK (game IN ('OW2', 'VAL', 'LOL', 'ETC')),
    memo          text,                                              -- 한 줄 메모 (200자)
    status        text        NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'USED', 'CLOSED')),
    tournament_id uuid        REFERENCES tournaments (id) ON DELETE SET NULL, -- 이 제보로 쓴 글
    close_reason  text,
    created_at    timestamptz NOT NULL DEFAULT now(),
    handled_at    timestamptz,
    CHECK (status <> 'CLOSED' OR close_reason IS NOT NULL)
);

CREATE INDEX idx_tournament_tips_open ON tournament_tips (created_at) WHERE status = 'OPEN';
CREATE INDEX idx_tournament_tips_user ON tournament_tips (user_id, created_at DESC);
