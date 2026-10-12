-- 5-2 디스코드 DM · 이메일 (#35)

-- ─────────── 발송 대기표 ───────────
-- 사이트 알림 한 건을 DM · 이메일로 보내는 일 하나 = 한 줄. 알림과 같은 트랜잭션에서 쌓고, 예약 작업이 10초마다 보냄.
-- 실패하면 1분 · 5분 · 30분 뒤 다시 (총 4번), 그래도 안 되면 FAILED. DM 이 안 되면 같은 알림의 이메일 줄을 만들어 대신 보냄.
-- notifications 는 파티션 표라 FK 없이 (id, created_at) 를 그대로 들고 있음
CREATE TABLE notification_deliveries (
    id              uuid        PRIMARY KEY DEFAULT uuidv7(),
    notification_id uuid        NOT NULL,
    notification_at timestamptz NOT NULL,                  -- notifications.created_at (파티션 키)
    user_id         uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    channel         text        NOT NULL CHECK (channel IN ('DM', 'EMAIL')),
    email_to        text,                                  -- 비면 회원 이메일 (공고 지원은 공고 연락 이메일)
    extra           jsonb       NOT NULL DEFAULT '{}',     -- DM 에 덧붙일 것 (note · inviteServerId · inviteFallback)
    status          text        NOT NULL DEFAULT 'PENDING'
                                CHECK (status IN ('PENDING', 'SENT', 'FAILED', 'SKIPPED')),
    attempts        int         NOT NULL DEFAULT 0,
    next_at         timestamptz NOT NULL DEFAULT now(),
    last_error      text,
    sent_at         timestamptz,
    created_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (notification_id, channel)                      -- 알림 하나에 DM · 이메일 한 번씩만
);

-- 보낼 차례인 줄 (예약 작업)
CREATE INDEX idx_deliveries_due ON notification_deliveries (next_at) WHERE status = 'PENDING';
CREATE INDEX idx_deliveries_user ON notification_deliveries (user_id);

-- ─────────── 클랜 등록: 봇 초대 기록 ───────────
-- 봇 초대 콜백에서 "이 회원이 이 서버에 봇을 초대함" 을 남김 → GET /api/clans/discord/verify 가 30분 안의 최근 것을 확인.
-- 초대한 사람의 디스코드 id 는 초대할 때 함께 받음 (디스코드 계정 연결 없이도 관리자 확인 가능). 회원마다 최근 것 하나
CREATE TABLE discord_bot_invites (
    user_id            uuid        PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    server_id          text        NOT NULL,
    inviter_discord_id text        NOT NULL,
    invited_at         timestamptz NOT NULL DEFAULT now()
);
