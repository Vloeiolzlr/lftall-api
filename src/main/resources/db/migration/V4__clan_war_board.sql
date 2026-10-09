-- V4: 클랜 · 게임 팀 · 클랜원 · 클랜원 모집 글 · 대전 게시판 · 클랜대전
-- 리그 · 랭킹은 게임 + 서버별. 리그(league)는 배정값이라 레이팅으로 바뀌지 않음 (승강전으로만).
-- 관리자 id 컬럼(decided_by)의 FK 는 V6 에서 붙입니다.

-- ─────────── 클랜 ───────────
CREATE TABLE clans (
    id                uuid        PRIMARY KEY DEFAULT uuidv7(),   -- = clanId
    tag               citext      NOT NULL CHECK (tag ~ '^[A-Za-z0-9]{2,5}$'),
    name              text        NOT NULL,
    intro             text        NOT NULL DEFAULT '',
    about             text,
    founded_year      smallint,
    schedule          text,
    voice             text,
    discord_server_id text        NOT NULL,
    discord_invite    text,                                       -- 클랜원에게만 응답
    leader_user_id    uuid        NOT NULL REFERENCES users (id),
    status            text        NOT NULL DEFAULT 'PENDING'
                                  CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'DISBANDED')),
    recruit_response  text,                                       -- "보통 하루 안에 답해요"
    auto_decline      boolean     NOT NULL DEFAULT false,         -- 최소 티어 미만 신청 막기
    name_changed_at   timestamptz,                                -- 이름 · 태그 변경은 월 1회
    verified_at       timestamptz,
    disbanded_at      timestamptz,
    last_active_at    timestamptz,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    CHECK ((status = 'DISBANDED') = (disbanded_at IS NOT NULL))
);

CREATE TRIGGER trg_clans_updated BEFORE UPDATE ON clans
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- 심사 중 · 인증된 클랜끼리 태그 · 디스코드 서버 중복 불가 (반려 · 해체된 건 다시 쓸 수 있음)
CREATE UNIQUE INDEX uq_clans_tag     ON clans (tag)               WHERE status IN ('PENDING', 'APPROVED');
CREATE UNIQUE INDEX uq_clans_discord ON clans (discord_server_id) WHERE status IN ('PENDING', 'APPROVED');
CREATE INDEX idx_clans_leader        ON clans (leader_user_id);
-- 클랜 찾기 ?sort=active · ?q= 이름 · 태그
CREATE INDEX idx_clans_active        ON clans (last_active_at DESC) WHERE status = 'APPROVED';
CREATE INDEX idx_clans_name_trgm     ON clans USING gin (name gin_trgm_ops);
CREATE INDEX idx_clans_tag_trgm      ON clans USING gin ((tag::text) gin_trgm_ops);

-- ─────────── 클랜 심사 (관리자) ───────────
CREATE TABLE clan_reviews (
    id                uuid        PRIMARY KEY DEFAULT uuidv7(),
    clan_id           uuid        NOT NULL REFERENCES clans (id),
    kind              text        NOT NULL CHECK (kind IN ('NEW', 'ADD_TEAM')),
    teams             jsonb       NOT NULL,                       -- ClanTeamApplication[]
    discord_check     jsonb       NOT NULL,                       -- 봇이 확인한 서버 정보 사본
    applicant_user_id uuid        NOT NULL REFERENCES users (id),
    status            text        NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED')),
    submitted_at      timestamptz NOT NULL DEFAULT now(),
    decided_by        uuid,                                       -- admin_accounts.id (FK 는 V6)
    decided_at        timestamptz,
    decision          text,
    reject_reasons    text[],
    allow_resubmit    boolean,
    CHECK ((status = 'PENDING') = (decided_at IS NULL))
);

CREATE UNIQUE INDEX uq_clan_reviews_pending ON clan_reviews (clan_id) WHERE status = 'PENDING';
CREATE INDEX idx_clan_reviews_clan      ON clan_reviews (clan_id, submitted_at DESC);
CREATE INDEX idx_clan_reviews_applicant ON clan_reviews (applicant_user_id);
-- 관리자 심사 목록 · 배지 건수 (/api/admin/counts → clans)
CREATE INDEX idx_clan_reviews_status    ON clan_reviews (status, submitted_at);

-- ─────────── 게임 팀 ───────────
-- 레이팅 · 리그 · 명단 · 모집은 팀마다 따로. league = null 이면 "배치 중".
CREATE TABLE clan_teams (
    id               uuid        PRIMARY KEY DEFAULT uuidv7(),
    clan_id          uuid        NOT NULL REFERENCES clans (id),
    game             text        NOT NULL CHECK (game IN ('OW2', 'VAL', 'LOL')),
    server           text        NOT NULL CHECK (server IN ('KR', 'ASIA', 'NA')),
    lead_user_id     uuid        NOT NULL REFERENCES users (id),
    status           text        NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'ACTIVE')),
    rating           int         NOT NULL DEFAULT 1000,
    league           text,
    placement_played smallint    NOT NULL DEFAULT 0 CHECK (placement_played >= 0),  -- 배치 5경기
    wins             int         NOT NULL DEFAULT 0 CHECK (wins >= 0),
    losses           int         NOT NULL DEFAULT 0 CHECK (losses >= 0),
    recruit_open     boolean     NOT NULL DEFAULT false,
    recruit_want     text[]      NOT NULL DEFAULT '{}',
    recruit_min_tier text,
    last_match_at    timestamptz,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    UNIQUE (clan_id, game),
    UNIQUE (id, clan_id, game)          -- clan_team_members 가 클랜 · 게임까지 맞는지 FK 로 확인
) WITH (fillfactor = 85, autovacuum_vacuum_scale_factor = 0.05, autovacuum_analyze_scale_factor = 0.02);

CREATE TRIGGER trg_clan_teams_updated BEFORE UPDATE ON clan_teams
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- 리그 랭킹 · 승강전 판정 · 클랜 찾기 ?game=&server=&league=&sort=rating
CREATE INDEX idx_clan_teams_rank    ON clan_teams (game, server, league, rating DESC) WHERE status = 'ACTIVE';
-- 클랜 찾기 ?recruiting=true
CREATE INDEX idx_clan_teams_recruit ON clan_teams (game, server) WHERE status = 'ACTIVE' AND recruit_open;
CREATE INDEX idx_clan_teams_lead    ON clan_teams (lead_user_id);

-- ─────────── 클랜원 ───────────
CREATE TABLE clan_members (
    clan_id   uuid        NOT NULL REFERENCES clans (id),
    user_id   uuid        NOT NULL REFERENCES users (id),
    role      text        NOT NULL DEFAULT 'MEMBER' CHECK (role IN ('LEADER', 'STAFF', 'MEMBER')),
    joined_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (clan_id, user_id)
);

CREATE UNIQUE INDEX uq_clan_members_leader ON clan_members (clan_id) WHERE role = 'LEADER';  -- 클랜장은 한 명
CREATE INDEX idx_clan_members_user ON clan_members (user_id);

-- 게임 팀 명단 — 클랜에서 내보내면(clan_members 삭제) 팀 명단에서도 자동으로 빠짐
CREATE TABLE clan_team_members (
    team_id       uuid        NOT NULL,
    clan_id       uuid        NOT NULL,
    game          text        NOT NULL,
    user_id       uuid        NOT NULL,
    position      text        NOT NULL,
    tier          text        NOT NULL,
    tier_division text,
    matches       int         NOT NULL DEFAULT 0 CHECK (matches >= 0),
    joined_at     timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (team_id, user_id),
    UNIQUE (game, user_id),             -- 한 사람은 게임마다 클랜 1곳
    FOREIGN KEY (team_id, clan_id, game) REFERENCES clan_teams (id, clan_id, game) ON DELETE CASCADE,
    FOREIGN KEY (clan_id, user_id)       REFERENCES clan_members (clan_id, user_id) ON DELETE CASCADE
);

CREATE INDEX idx_clan_team_members_clan_user ON clan_team_members (clan_id, user_id);
CREATE INDEX idx_clan_team_members_user      ON clan_team_members (user_id);

-- ─────────── 클랜원 모집 글 ───────────
-- 클랜 전체 단위. 마감일은 날짜 + 기준 시간대, closes_at 이 지나면 자동 마감 (상시 모집은 null).
CREATE TABLE clan_recruits (
    id             uuid        PRIMARY KEY DEFAULT uuidv7(),   -- = recruitId
    clan_id        uuid        NOT NULL REFERENCES clans (id),
    author_user_id uuid        NOT NULL REFERENCES users (id),
    title          text        NOT NULL,
    extra_games    text[]      NOT NULL DEFAULT '{}' CHECK (cardinality(extra_games) <= 5),
    activities     text[]      NOT NULL DEFAULT '{}',
    conditions     text[]      NOT NULL DEFAULT '{}' CHECK (conditions <@ ARRAY['voice', 'adult', 'twice']),
    body           text        NOT NULL DEFAULT '',
    image_url      text,
    image_width    int         CHECK (image_width > 0),
    image_height   int         CHECK (image_height > 0),
    status         text        NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'OPEN', 'CLOSED')),
    closes_on      date,
    closes_tz      text,
    closes_at      timestamptz,
    views          bigint      NOT NULL DEFAULT 0,
    hidden_at      timestamptz,
    hidden_reason  text,
    posted_at      timestamptz,                                -- 처음 게시한 시각 (임시저장은 null)
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    CHECK ((closes_on IS NULL) = (closes_tz IS NULL) AND (closes_on IS NULL) = (closes_at IS NULL)),
    CHECK ((image_url IS NULL) = (image_width IS NULL) AND (image_url IS NULL) = (image_height IS NULL)),
    CHECK (status = 'DRAFT' OR posted_at IS NOT NULL)
) WITH (fillfactor = 85, autovacuum_vacuum_scale_factor = 0.05, autovacuum_analyze_scale_factor = 0.02);

CREATE TRIGGER trg_clan_recruits_updated BEFORE UPDATE ON clan_recruits
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- 모집 목록: OPEN 만 · 최근 등록순 · ?act=&cond=
CREATE INDEX idx_clan_recruits_list   ON clan_recruits (posted_at DESC) WHERE status = 'OPEN' AND hidden_at IS NULL;
CREATE INDEX idx_clan_recruits_acts   ON clan_recruits USING gin (activities);
CREATE INDEX idx_clan_recruits_conds  ON clan_recruits USING gin (conditions);
CREATE INDEX idx_clan_recruits_title_trgm ON clan_recruits USING gin (title gin_trgm_ops);
-- 자동 마감 작업
CREATE INDEX idx_clan_recruits_closes ON clan_recruits (closes_at) WHERE status = 'OPEN';
-- 클랜 관리 · 모집 글 탭
CREATE INDEX idx_clan_recruits_clan   ON clan_recruits (clan_id, created_at DESC);
CREATE INDEX idx_clan_recruits_author ON clan_recruits (author_user_id);

-- ─────────── 대전 게시판 ───────────
-- 상대 구함 · 용병 구함은 클랜 팀 글(clan_team_id 있음), 용병 지원은 선수 글(clan_team_id 없음).
-- 경기 시각(starts_at)이 지나면 자동으로 내림.
CREATE TABLE board_posts (
    id             uuid        PRIMARY KEY DEFAULT uuidv7(),
    kind           text        NOT NULL CHECK (kind IN ('MATCH', 'MERC_WANTED', 'MERC_OFFER')),
    game           text        NOT NULL CHECK (game IN ('OW2', 'VAL', 'LOL')),
    server         text        NOT NULL CHECK (server IN ('KR', 'ASIA', 'NA')),
    league         text        NOT NULL,
    author_user_id uuid        NOT NULL REFERENCES users (id),
    clan_team_id   uuid        REFERENCES clan_teams (id),
    title          text        NOT NULL,
    positions      text[]      NOT NULL DEFAULT '{}',
    starts_at      timestamptz NOT NULL,
    format         text,
    body           text        NOT NULL DEFAULT '',
    roster         jsonb,                                      -- RosterMember[] (상대 구함 ≥ 5 · 용병 구함 ≥ 1)
    min_tier       text,
    merc_tier      jsonb,                                      -- [포지션, 티어] (용병 지원)
    status         text        NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'CLOSED')),
    closed_at      timestamptz,
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    CHECK ((kind = 'MERC_OFFER') = (clan_team_id IS NULL))
);

CREATE TRIGGER trg_board_posts_updated BEFORE UPDATE ON board_posts
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- 게시판 ?game=&server= · 경기 시각 순
CREATE INDEX idx_board_posts_list   ON board_posts (game, server, starts_at) WHERE status = 'OPEN';
-- 자동 내림 작업
CREATE INDEX idx_board_posts_starts ON board_posts (starts_at) WHERE status = 'OPEN';
CREATE INDEX idx_board_posts_author ON board_posts (author_user_id, created_at DESC);
CREATE INDEX idx_board_posts_team   ON board_posts (clan_team_id);

-- ─────────── 클랜대전 ───────────
-- a = 신청한 팀, b = 받은 팀. 스코어는 각 팀 기준 문자열 ("3 : 2").
-- 화면 상태(INCOMING · OUTGOING · CONFIRM · WAITING …)는 보는 팀 기준으로 서버가 계산.
CREATE TABLE clan_wars (
    id              uuid        PRIMARY KEY DEFAULT uuidv7(),
    game            text        NOT NULL CHECK (game IN ('OW2', 'VAL', 'LOL')),
    server          text        NOT NULL CHECK (server IN ('KR', 'ASIA', 'NA')),
    team_a_id       uuid        NOT NULL REFERENCES clan_teams (id),
    team_b_id       uuid        NOT NULL REFERENCES clan_teams (id),
    kind            text        NOT NULL DEFAULT 'MATCH' CHECK (kind IN ('MATCH', 'SEASON')),
    promo           boolean     NOT NULL DEFAULT false,         -- 승강전 (레이팅 1.5배)
    format          text        NOT NULL CHECK (format IN ('단판', '3판 2선승', '5판 3선승')),
    starts_at       timestamptz NOT NULL,
    message         text,
    board_post_id   uuid        REFERENCES board_posts (id),     -- 게시판 상대 구함에서 잡힌 경기
    state           text        NOT NULL DEFAULT 'PROPOSED'
                                CHECK (state IN ('PROPOSED', 'SCHEDULED', 'REPORTING', 'DISPUTE', 'DONE', 'CANCELED')),
    a_report        text,
    b_report        text,
    a_reported_at   timestamptz,
    b_reported_at   timestamptz,
    final_score     text,                                       -- a 기준
    winner_team_id  uuid,
    a_delta         int,
    b_delta         int,
    auto_confirm_at timestamptz,                                -- 한쪽만 입력 → 48시간 뒤 확정
    confirmed_at    timestamptz,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    CHECK (team_a_id <> team_b_id),
    CHECK (winner_team_id IS NULL OR winner_team_id IN (team_a_id, team_b_id)),
    CHECK ((state = 'DONE') = (confirmed_at IS NOT NULL))
) WITH (fillfactor = 90, autovacuum_vacuum_scale_factor = 0.05, autovacuum_analyze_scale_factor = 0.02);

CREATE TRIGGER trg_clan_wars_updated BEFORE UPDATE ON clan_wars
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- 클랜대전 화면: 팀별 진행 중 · 기록
CREATE INDEX idx_clan_wars_a       ON clan_wars (team_a_id, starts_at DESC);
CREATE INDEX idx_clan_wars_b       ON clan_wars (team_b_id, starts_at DESC);
-- 48시간 자동 확정 작업
CREATE INDEX idx_clan_wars_confirm ON clan_wars (auto_confirm_at) WHERE state = 'REPORTING';
CREATE INDEX idx_clan_wars_board   ON clan_wars (board_post_id);

-- 출전 명단 (오버워치 탱1 · 딜2 · 힐2 + 교체 2 / 발로란트 5 + 교체 2)
CREATE TABLE clan_war_lineups (
    war_id   uuid    NOT NULL REFERENCES clan_wars (id) ON DELETE CASCADE,
    team_id  uuid    NOT NULL REFERENCES clan_teams (id),
    user_id  uuid    NOT NULL REFERENCES users (id),
    position text    NOT NULL,
    tier     text    NOT NULL,
    is_sub   boolean NOT NULL DEFAULT false,
    PRIMARY KEY (war_id, user_id)
);

CREATE INDEX idx_clan_war_lineups_team ON clan_war_lineups (team_id);
CREATE INDEX idx_clan_war_lineups_user ON clan_war_lineups (user_id);

-- 일정 변경 · 취소 요청 · 역제안 — 한 경기에 대기 중인 요청 하나, 24시간 지나면 만료
CREATE TABLE clan_war_requests (
    id          uuid        PRIMARY KEY DEFAULT uuidv7(),
    war_id      uuid        NOT NULL REFERENCES clan_wars (id) ON DELETE CASCADE,
    type        text        NOT NULL CHECK (type IN ('RESCHEDULE', 'CANCEL', 'COUNTER')),
    by_team_id  uuid        NOT NULL REFERENCES clan_teams (id),
    proposed_at timestamptz,                                    -- 바꾸려는 경기 시각
    note        text,
    status      text        NOT NULL DEFAULT 'PENDING'
                            CHECK (status IN ('PENDING', 'ACCEPTED', 'DECLINED', 'EXPIRED', 'WITHDRAWN')),
    expires_at  timestamptz NOT NULL,
    answered_at timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now(),
    CHECK (type = 'CANCEL' OR proposed_at IS NOT NULL)
);

CREATE UNIQUE INDEX uq_clan_war_requests_pending ON clan_war_requests (war_id) WHERE status = 'PENDING';
CREATE INDEX idx_clan_war_requests_war     ON clan_war_requests (war_id, created_at DESC);
CREATE INDEX idx_clan_war_requests_team    ON clan_war_requests (by_team_id);
-- 24시간 만료 작업
CREATE INDEX idx_clan_war_requests_expires ON clan_war_requests (expires_at) WHERE status = 'PENDING';

-- 증빙 — 결과 스크린샷(최대 5장) · 노쇼 신고(1장 이상) · 소명
CREATE TABLE clan_war_evidence (
    id          uuid        PRIMARY KEY DEFAULT uuidv7(),
    war_id      uuid        NOT NULL REFERENCES clan_wars (id) ON DELETE CASCADE,
    team_id     uuid        NOT NULL REFERENCES clan_teams (id),
    kind        text        NOT NULL CHECK (kind IN ('REPORT', 'NOSHOW', 'EXPLAIN')),
    text        text,
    screenshots text[]      NOT NULL DEFAULT '{}' CHECK (cardinality(screenshots) <= 5),
    created_at  timestamptz NOT NULL DEFAULT now(),
    CHECK (kind <> 'NOSHOW' OR cardinality(screenshots) >= 1)
);

CREATE INDEX idx_clan_war_evidence_war  ON clan_war_evidence (war_id, created_at);
CREATE INDEX idx_clan_war_evidence_team ON clan_war_evidence (team_id);

-- 분쟁 (결과 불일치 · 노쇼) — 경기마다 하나
CREATE TABLE clan_war_disputes (
    id            uuid        PRIMARY KEY DEFAULT uuidv7(),
    war_id        uuid        NOT NULL UNIQUE REFERENCES clan_wars (id),
    kind          text        NOT NULL CHECK (kind IN ('MISMATCH', 'NOSHOW')),
    status        text        NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'DECIDED')),
    opened_at     timestamptz NOT NULL DEFAULT now(),
    explain_until timestamptz,                                  -- 노쇼: 24시간 안에 소명 없으면 몰수승
    outcome       text        CHECK (outcome IN ('A', 'B', 'VOID')),
    score         text,
    reason        text,
    decided_by    uuid,                                         -- admin_accounts.id (FK 는 V6), 자동 몰수승이면 null
    decided_at    timestamptz,
    CHECK ((status = 'OPEN') = (decided_at IS NULL)),
    CHECK (status = 'OPEN' OR outcome IS NOT NULL),
    CHECK (kind <> 'NOSHOW' OR explain_until IS NOT NULL)
);

-- 관리자 분쟁 목록 · 배지 건수 (/api/admin/counts → disputes)
CREATE INDEX idx_clan_war_disputes_status  ON clan_war_disputes (status, opened_at);
-- 노쇼 24시간 몰수승 작업
CREATE INDEX idx_clan_war_disputes_explain ON clan_war_disputes (explain_until) WHERE status = 'OPEN' AND kind = 'NOSHOW';

-- 리그 변경 이력 (배치 · 승격 · 강등 · 관리자)
CREATE TABLE clan_team_league_changes (
    id          uuid        PRIMARY KEY DEFAULT uuidv7(),
    team_id     uuid        NOT NULL REFERENCES clan_teams (id),
    from_league text,                                           -- null = 배치 중이었음
    to_league   text        NOT NULL,
    cause       text        NOT NULL CHECK (cause IN ('PLACEMENT', 'PROMOTION', 'RELEGATION', 'ADMIN')),
    war_id      uuid        REFERENCES clan_wars (id),
    at          timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_league_changes_team ON clan_team_league_changes (team_id, at DESC);
CREATE INDEX idx_league_changes_war  ON clan_team_league_changes (war_id);
