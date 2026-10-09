-- V6: 관리자 계정 · 신고 · 회원 제재 · 배너 · 서비스 공지 · 처리 기록
-- 처리 기록(audit_log)은 월별 파티션 + INSERT 만 허용 (수정 · 삭제 · 비우기 모두 거절, 파티션도 안 지움).

-- ─────────── 관리자 계정 ───────────
-- 초대(INVITED) 때는 아직 회원이 없어서 user_id 가 비어 있고, 링크로 가입하면 채워짐 (ACTIVE).
CREATE TABLE admin_accounts (
    id                uuid        PRIMARY KEY DEFAULT uuidv7(),   -- = adminId
    user_id           uuid        UNIQUE REFERENCES users (id),
    name              text        NOT NULL,
    email             citext      NOT NULL UNIQUE,
    level             text        NOT NULL CHECK (level IN ('SUPER', 'OPERATOR')),
    status            text        NOT NULL DEFAULT 'INVITED' CHECK (status IN ('ACTIVE', 'INVITED', 'DISABLED')),
    totp_secret       text,                                       -- 2단계 인증 (null = 아직 등록 전)
    invite_token_hash text        UNIQUE,
    invite_expires_at timestamptz,                                -- 초대 링크 72시간
    invited_by        uuid        REFERENCES admin_accounts (id),
    invited_at        timestamptz,
    joined_at         timestamptz,
    last_login_at     timestamptz,
    last_location     text,
    disabled_at       timestamptz,
    disabled_by       uuid        REFERENCES admin_accounts (id),
    disabled_reason   text,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    CHECK (status <> 'INVITED'  OR (invite_token_hash IS NOT NULL AND invite_expires_at IS NOT NULL)),
    CHECK (status <> 'ACTIVE'   OR user_id IS NOT NULL),
    CHECK (status <> 'DISABLED' OR disabled_at IS NOT NULL)
);

CREATE TRIGGER trg_admin_accounts_updated BEFORE UPDATE ON admin_accounts
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- "마지막 SUPER 강등 금지" 확인
CREATE INDEX idx_admin_accounts_level ON admin_accounts (level) WHERE status = 'ACTIVE';

-- 앞 단계 표의 관리자 id 에 FK (관리자 계정은 지우지 않으므로 인덱스는 생략)
ALTER TABLE org_verifications ADD FOREIGN KEY (decided_by) REFERENCES admin_accounts (id);
ALTER TABLE clan_reviews      ADD FOREIGN KEY (decided_by) REFERENCES admin_accounts (id);
ALTER TABLE clan_war_disputes ADD FOREIGN KEY (decided_by) REFERENCES admin_accounts (id);

-- ─────────── 신고 ───────────
-- 같은 대상 신고는 처리 전까지 한 묶음(report_cases)으로 모임.
CREATE TABLE report_cases (
    id            uuid        PRIMARY KEY DEFAULT uuidv7(),   -- = reportId (ReportCase)
    kind          text        NOT NULL CHECK (kind IN ('POSTING', 'PROFILE', 'ORG', 'RECRUIT')),  -- 공고 · 프로필 · 구단 · 모집
    target_id     uuid        NOT NULL,
    status        text        NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'CLOSED')),
    urgent        boolean     NOT NULL DEFAULT false,
    snapshot      jsonb       NOT NULL,                       -- 신고 시점 사본 { tags, body }
    flagged       text[]      NOT NULL DEFAULT '{}',          -- 서버 자동 감지 (외부 링크 · 선입금 …)
    first_at      timestamptz NOT NULL DEFAULT now(),
    action        text        CHECK (action IN ('HIDE', 'WARN', 'SUSPEND', 'DISMISS')),
    suspend_days  text        CHECK (suspend_days IN ('3', '7', '30', 'PERM')),
    owner_message text,
    decided_by    uuid        REFERENCES admin_accounts (id),
    decided_at    timestamptz,
    decision_note text,
    CHECK ((status = 'OPEN') = (decided_at IS NULL)),
    CHECK (status = 'OPEN' OR action IS NOT NULL),
    CHECK ((action = 'SUSPEND') = (suspend_days IS NOT NULL))
);

CREATE UNIQUE INDEX uq_report_cases_open ON report_cases (kind, target_id) WHERE status = 'OPEN';
-- 관리자 신고 목록 · 배지 건수 (/api/admin/counts → reports)
CREATE INDEX idx_report_cases_status ON report_cases (status, urgent DESC, first_at);
-- 관리자 공고 관리의 openReports · 대상별 이력
CREATE INDEX idx_report_cases_target ON report_cases (kind, target_id);

CREATE TABLE reports (
    id               uuid        PRIMARY KEY DEFAULT uuidv7(),
    case_id          uuid        NOT NULL REFERENCES report_cases (id),
    kind             text        NOT NULL CHECK (kind IN ('POSTING', 'PROFILE', 'ORG', 'RECRUIT')),
    target_id        uuid        NOT NULL,
    reporter_user_id uuid        NOT NULL REFERENCES users (id),
    reason           text        NOT NULL,
    text             text,
    created_at       timestamptz NOT NULL DEFAULT now(),
    UNIQUE (kind, target_id, reporter_user_id)   -- 같은 대상 중복 신고 → 409 · GET /api/reports/mine
);

CREATE INDEX idx_reports_case     ON reports (case_id, created_at);
CREATE INDEX idx_reports_reporter ON reports (reporter_user_id);

-- ─────────── 회원 제재 이력 ───────────
-- 경고 3회 누적 자동 7일 정지는 admin_id 없이 남음.
CREATE TABLE member_sanctions (
    id             uuid        PRIMARY KEY DEFAULT uuidv7(),
    user_id        uuid        NOT NULL REFERENCES users (id),
    type           text        NOT NULL CHECK (type IN ('WARN', 'SUSPEND', 'UNSUSPEND', 'WITHDRAW')),
    days           text        CHECK (days IN ('3', '7', '30', 'PERM')),
    until          timestamptz,
    reason         text,
    message        text,                                       -- 회원에게 보낸 안내
    memo           text,                                       -- 관리자끼리
    admin_id       uuid        REFERENCES admin_accounts (id),
    report_case_id uuid        REFERENCES report_cases (id),
    created_at     timestamptz NOT NULL DEFAULT now(),
    CHECK ((type = 'SUSPEND') = (days IS NOT NULL)),
    CHECK (type <> 'SUSPEND' OR days = 'PERM' OR until IS NOT NULL)
);

CREATE INDEX idx_member_sanctions_user  ON member_sanctions (user_id, created_at DESC);
CREATE INDEX idx_member_sanctions_admin ON member_sanctions (admin_id);
CREATE INDEX idx_member_sanctions_case  ON member_sanctions (report_case_id);

-- ─────────── 배너 ───────────
-- 슬롯 전체를 한 번에 저장(PUT)하므로 순서 중복 검사는 트랜잭션 끝에 (DEFERRABLE).
CREATE TABLE banners (
    id         uuid        PRIMARY KEY DEFAULT uuidv7(),   -- = bannerId
    slot       text        NOT NULL CHECK (slot IN ('hero', 'band', 'list')),
    sort_order int         NOT NULL CHECK (sort_order >= 0),
    name       text        NOT NULL,
    image_url  text        NOT NULL,
    alt        text        NOT NULL DEFAULT '',
    href       text        NOT NULL DEFAULT '',
    new_tab    boolean     NOT NULL DEFAULT false,
    start_on   date,                                       -- null = 즉시
    end_on     date,                                       -- null = 계속
    tz         text        NOT NULL DEFAULT 'Asia/Seoul',  -- 노출 기간의 기준 시간대
    enabled    boolean     NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT uq_banners_order UNIQUE (slot, sort_order) DEFERRABLE INITIALLY DEFERRED,
    CHECK (end_on IS NULL OR start_on IS NULL OR start_on <= end_on)
);

CREATE TRIGGER trg_banners_updated BEFORE UPDATE ON banners
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- ─────────── 서비스 공지 ───────────
CREATE TABLE notices (
    id           uuid        PRIMARY KEY DEFAULT uuidv7(),   -- = noticeId
    kind         text        NOT NULL CHECK (kind IN ('MAINT', 'UPDATE', 'POLICY', 'EVENT')),
    title        text        NOT NULL,
    summary      text,                                       -- 상단 띠 보조 문구
    body         text        NOT NULL DEFAULT '',
    info         jsonb       NOT NULL DEFAULT '[]',          -- [{k, v}]
    pinned       boolean     NOT NULL DEFAULT false,         -- 사이트 상단 띠
    start_at     timestamptz,                                -- null = 지금
    end_at       timestamptz,                                -- null = 계속
    status       text        NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'SCHEDULED', 'PUBLISHED', 'ENDED')),
    mail         boolean     NOT NULL DEFAULT false,
    dm           boolean     NOT NULL DEFAULT false,
    audience     text        NOT NULL DEFAULT 'ALL' CHECK (audience IN ('ALL', 'PLAYER', 'ORG')),
    sent_summary text,
    sent_at      timestamptz,                                -- 발송하면 잠금 (다시 보낼 수 없음)
    published_at timestamptz,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    CHECK (end_at IS NULL OR start_at IS NULL OR start_at < end_at)
);

CREATE TRIGGER trg_notices_updated BEFORE UPDATE ON notices
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- 사용자 공지 목록 (게시 중) · 관리자 목록
CREATE INDEX idx_notices_status ON notices (status, start_at DESC);
-- 상단 띠는 하나만
CREATE UNIQUE INDEX uq_notices_pinned ON notices (pinned) WHERE pinned AND status = 'PUBLISHED';

-- ─────────── 처리 기록 (월별 파티션 · 지울 수 없음) ───────────
CREATE TABLE audit_log (
    id           uuid        NOT NULL DEFAULT uuidv7(),
    at           timestamptz NOT NULL DEFAULT now(),
    admin_id     uuid        REFERENCES admin_accounts (id),   -- 자동 처리면 null
    actor_name   text        NOT NULL,                          -- 그때의 표시 이름 ("운영자 민지")
    action       text        NOT NULL,
    category     text        NOT NULL CHECK (category IN ('REVIEW', 'CONTENT', 'SANCTION', 'IRREVERSIBLE', 'SITE', 'ADMIN')),
    tone         text        NOT NULL CHECK (tone IN ('approve', 'reject', 'suspend', 'hide', 'banner')),
    target_type  text,
    target_id    text,
    target_label text        NOT NULL DEFAULT '',
    note         text        NOT NULL DEFAULT '',
    ip           inet,
    link         text        CHECK (link IN ('verify', 'reports', 'members', 'postings', 'banners', 'notices', 'admins')),
    PRIMARY KEY (id, at)
) PARTITION BY RANGE (at);

-- 처리 기록 화면: 기간 · 관리자 · 종류
CREATE INDEX idx_audit_log_at       ON audit_log (at DESC);
CREATE INDEX idx_audit_log_admin    ON audit_log (admin_id, at DESC);
CREATE INDEX idx_audit_log_category ON audit_log (category, at DESC);

-- UPDATE · DELETE 막기 — 행 트리거는 부모에 걸면 모든 파티션에 자동 적용
CREATE TRIGGER trg_audit_log_lock BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH ROW EXECUTE FUNCTION reject_change();
CREATE TRIGGER trg_audit_log_no_truncate BEFORE TRUNCATE ON audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION reject_change();

-- TRUNCATE 트리거는 파티션으로 복사되지 않으므로 파티션마다 붙임.
-- 앱은 처리 기록 파티션을 만들 때 ensure_monthly_partitions 대신 이 함수를 부름.
CREATE FUNCTION ensure_audit_partitions(p_months_ahead int)
RETURNS int
LANGUAGE plpgsql AS $$
DECLARE
    v_made  int := ensure_monthly_partitions('audit_log', p_months_ahead);
    v_child record;
BEGIN
    FOR v_child IN
        SELECT c.relname
        FROM pg_inherits i
        JOIN pg_class c ON c.oid = i.inhrelid
        WHERE i.inhparent = 'audit_log'::regclass
          AND NOT EXISTS (SELECT 1 FROM pg_trigger t
                          WHERE t.tgrelid = c.oid AND t.tgname = 'trg_audit_part_no_truncate')
    LOOP
        EXECUTE format('CREATE TRIGGER trg_audit_part_no_truncate BEFORE TRUNCATE ON %I '
                       'FOR EACH STATEMENT EXECUTE FUNCTION reject_change()', v_child.relname);
    END LOOP;
    RETURN v_made;
END;
$$;

-- 이번 달 + 다음 3달. INSERT 만 있어서 autovacuum 기본값 그대로.
SELECT ensure_audit_partitions(3);
