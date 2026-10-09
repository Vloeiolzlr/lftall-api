-- V5: 신청함 · 사이트 알림
-- 알림은 월별 파티션 (created_at 기준). 90일 지난 달은 drop_old_partitions() 로 파티션째 지움.

-- ─────────── 신청함 ───────────
-- 받은 · 보낸 신청(대전 · 용병 · 용병 제안 · 가입 · 클랜대전)을 한 표로.
-- 디스코드 공개 규칙(BACKEND.md 4장)은 status 로 판단:
--   받는 쪽 → 신청자 디스코드: PENDING · ACCEPTED 일 때
--   신청자 → 받는 쪽 디스코드: ACCEPTED 일 때만
CREATE TABLE requests (
    id            uuid        PRIMARY KEY DEFAULT uuidv7(),
    kind          text        NOT NULL CHECK (kind IN ('MATCH', 'MERC', 'OFFER', 'JOIN', 'WAR')),
    status        text        NOT NULL DEFAULT 'PENDING'
                              CHECK (status IN ('PENDING', 'ACCEPTED', 'DECLINED', 'CLOSED', 'CANCELED')),
    from_user_id  uuid        NOT NULL REFERENCES users (id),   -- 보낸 사람
    from_team_id  uuid        REFERENCES clan_teams (id),        -- 클랜 팀으로 보낸 신청 (대전 · 클랜대전)
    to_user_id    uuid        REFERENCES users (id),             -- 받는 사람 (선수 글 · 개인)
    to_clan_id    uuid        REFERENCES clans (id),             -- 받는 클랜 (클랜장 · 운영진이 봄)
    board_post_id uuid        REFERENCES board_posts (id),       -- MATCH · MERC · OFFER
    recruit_id    uuid        REFERENCES clan_recruits (id),     -- JOIN (모집 글로 들어온 가입)
    clan_team_id  uuid        REFERENCES clan_teams (id),        -- JOIN (클랜 프로필에서 팀 지정 가입)
    war_id        uuid        REFERENCES clan_wars (id),         -- WAR
    position      text,
    message       text        NOT NULL DEFAULT '',
    payload       jsonb       NOT NULL DEFAULT '{}',             -- 신청 시점 사본 (명단 · 티어 · 관심 게임 …)
    from_unread   boolean     NOT NULL DEFAULT false,
    to_unread     boolean     NOT NULL DEFAULT true,
    expires_at    timestamptz,                                   -- 48시간 답이 없으면 자동 마감
    decided_at    timestamptz,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    CHECK (to_user_id IS NOT NULL OR to_clan_id IS NOT NULL),
    CHECK (kind NOT IN ('MATCH', 'MERC', 'OFFER') OR board_post_id IS NOT NULL),
    CHECK (kind <> 'JOIN' OR (to_clan_id IS NOT NULL AND (recruit_id IS NOT NULL OR clan_team_id IS NOT NULL))),
    CHECK (kind <> 'WAR' OR war_id IS NOT NULL),
    CHECK ((status = 'PENDING') = (decided_at IS NULL))
) WITH (fillfactor = 90, autovacuum_vacuum_scale_factor = 0.02, autovacuum_analyze_scale_factor = 0.01);

CREATE TRIGGER trg_requests_updated BEFORE UPDATE ON requests
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- 같은 대상에 대기 중인 신청은 하나 (팀마다 대기 가입 신청 1개 포함)
CREATE UNIQUE INDEX uq_requests_board_user ON requests (board_post_id, from_user_id) WHERE status = 'PENDING' AND board_post_id IS NOT NULL;
CREATE UNIQUE INDEX uq_requests_board_team ON requests (board_post_id, from_team_id) WHERE status = 'PENDING' AND board_post_id IS NOT NULL AND from_team_id IS NOT NULL;
CREATE UNIQUE INDEX uq_requests_recruit    ON requests (recruit_id, from_user_id)    WHERE status = 'PENDING' AND recruit_id IS NOT NULL;
CREATE UNIQUE INDEX uq_requests_team_join  ON requests (clan_team_id, from_user_id)  WHERE status = 'PENDING' AND clan_team_id IS NOT NULL;

-- 신청함 목록 GET /api/inbox (받은 · 보낸, 최신순)
CREATE INDEX idx_requests_to_user   ON requests (to_user_id, created_at DESC);
CREATE INDEX idx_requests_to_clan   ON requests (to_clan_id, created_at DESC);
CREATE INDEX idx_requests_from_user ON requests (from_user_id, created_at DESC);
CREATE INDEX idx_requests_from_team ON requests (from_team_id);
-- 헤더 배지 GET /api/inbox/count → { pending }
CREATE INDEX idx_requests_pending_user ON requests (to_user_id) WHERE status = 'PENDING';
CREATE INDEX idx_requests_pending_clan ON requests (to_clan_id) WHERE status = 'PENDING';
-- 48시간 자동 마감 작업
CREATE INDEX idx_requests_expires   ON requests (expires_at) WHERE status = 'PENDING';
-- 글 마감 · 수정 알림 시 그 글의 신청 찾기
CREATE INDEX idx_requests_board     ON requests (board_post_id);
CREATE INDEX idx_requests_recruit   ON requests (recruit_id);
CREATE INDEX idx_requests_team      ON requests (clan_team_id);
CREATE INDEX idx_requests_war       ON requests (war_id);

-- ─────────── 사이트 알림 (월별 파티션) ───────────
-- AppNotification { id, kind, at(=created_at), title, body?, href, cta, dm, unread(=read_at IS NULL) }
-- 파티션 키(created_at)가 PK 에 들어가야 해서 PK 는 (id, created_at). id 로 찾을 때도 이 인덱스를 씀.
CREATE TABLE notifications (
    id         uuid        NOT NULL DEFAULT uuidv7(),
    user_id    uuid        NOT NULL REFERENCES users (id),
    kind       text        NOT NULL CHECK (kind IN ('APPLY', 'RESULT', 'WAR', 'POSTING', 'NOTICE', 'REPORT')),
    title      text        NOT NULL,
    body       text,
    href       text        NOT NULL,                             -- 사이트 안 경로 (/inbox?id=…)
    cta        text        NOT NULL,
    dm         boolean     NOT NULL DEFAULT false,               -- 같은 문구로 디스코드 DM 도 보냈는지
    read_at    timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (id, created_at)
) PARTITION BY RANGE (created_at);

-- 부모에 만든 인덱스는 모든 파티션(앞으로 만들 것 포함)에 자동으로 생김
-- 알림 목록 ?cursor= (최신순, 커서 = created_at + id)
CREATE INDEX idx_notifications_user   ON notifications (user_id, created_at DESC, id);
-- 안 읽은 알림 수 · 모두 읽음
CREATE INDEX idx_notifications_unread ON notifications (user_id) WHERE read_at IS NULL;

-- 이번 달 + 다음 3달 파티션. 이후는 앱이 매일 같은 함수를 부름.
-- 읽음 처리 UPDATE 가 많아 autovacuum 을 자주, fillfactor 로 HOT 업데이트 여유.
SELECT ensure_monthly_partitions('notifications', 3,
    'fillfactor = 90, autovacuum_vacuum_scale_factor = 0.02, autovacuum_analyze_scale_factor = 0.01');
