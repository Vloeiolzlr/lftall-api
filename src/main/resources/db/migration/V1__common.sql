-- V1: 공통 — 확장 · 공통 함수 · ShedLock
-- 시각은 모두 timestamptz(UTC). PK 는 uuid + uuidv7() (PostgreSQL 18 내장).

-- ─────────── 확장 ───────────
CREATE EXTENSION IF NOT EXISTS citext;   -- 대소문자 무시 문자열 (이메일 · 클랜 태그)
CREATE EXTENSION IF NOT EXISTS pg_trgm;  -- 부분 검색 인덱스 (?q=)

-- ─────────── updated_at 자동 갱신 ───────────
-- 사용: CREATE TRIGGER trg_x_updated BEFORE UPDATE ON x FOR EACH ROW EXECUTE FUNCTION set_updated_at();
CREATE FUNCTION set_updated_at() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    NEW.updated_at := now();
    RETURN NEW;
END;
$$;

-- ─────────── 지울 수 없는 표 ───────────
-- 처리 기록(audit_log)처럼 INSERT 만 허용하는 표에 붙입니다 (UPDATE · DELETE · TRUNCATE 거절).
CREATE FUNCTION reject_change() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only (% not allowed)', TG_TABLE_NAME, TG_OP
        USING ERRCODE = 'insufficient_privilege';
END;
$$;

-- ─────────── 월별 파티션 만들기 ───────────
-- 이번 달(UTC)부터 p_months_ahead 달 뒤까지 없는 파티션을 만듭니다. 이름: {부모}_YYYY_MM
-- p_storage: 새 파티션에 줄 저장 옵션 (예: 'fillfactor=90, autovacuum_vacuum_scale_factor=0.02')
--            파티션 표는 부모의 autovacuum 설정을 물려받지 않아서 파티션마다 줍니다.
-- 앱이 매일 @Scheduled 로 부릅니다 (V5 · V6 에서 처음 한 번 부름).
CREATE FUNCTION ensure_monthly_partitions(p_parent text, p_months_ahead int, p_storage text DEFAULT NULL)
RETURNS int
LANGUAGE plpgsql AS $$
DECLARE
    v_month date := date_trunc('month', now() AT TIME ZONE 'UTC')::date;
    v_from  date;
    v_name  text;
    v_made  int := 0;
BEGIN
    FOR i IN 0..p_months_ahead LOOP
        v_from := (v_month + make_interval(months => i))::date;
        v_name := format('%s_%s', p_parent, to_char(v_from, 'YYYY_MM'));
        IF to_regclass(v_name) IS NULL THEN
            EXECUTE format(
                'CREATE TABLE %I PARTITION OF %I FOR VALUES FROM (%L) TO (%L)%s',
                v_name, p_parent,
                (v_from::timestamp AT TIME ZONE 'UTC'),
                ((v_from + interval '1 month')::timestamp AT TIME ZONE 'UTC'),
                CASE WHEN p_storage IS NULL THEN '' ELSE format(' WITH (%s)', p_storage) END
            );
            v_made := v_made + 1;
        END IF;
    END LOOP;
    RETURN v_made;
END;
$$;

-- ─────────── 오래된 월별 파티션 지우기 ───────────
-- 끝나는 시각이 now() - p_keep 보다 이른 파티션만 DROP 합니다 (행 단위 DELETE 없음).
-- 알림: drop_old_partitions('notifications', interval '90 days')
-- 처리 기록(audit_log)은 지울 수 없게 막아 둡니다.
CREATE FUNCTION drop_old_partitions(p_parent text, p_keep interval)
RETURNS int
LANGUAGE plpgsql AS $$
DECLARE
    v_child   record;
    v_month   date;
    v_dropped int := 0;
BEGIN
    IF p_parent = 'audit_log' THEN
        RAISE EXCEPTION 'audit_log partitions must never be dropped';
    END IF;
    FOR v_child IN
        SELECT c.relname
        FROM pg_inherits i
        JOIN pg_class c ON c.oid = i.inhrelid
        WHERE i.inhparent = p_parent::regclass
    LOOP
        -- 이름 끝 YYYY_MM 에서 그 달을 읽음
        v_month := to_date(right(v_child.relname, 7), 'YYYY_MM');
        IF ((v_month + interval '1 month')::timestamp AT TIME ZONE 'UTC') < now() - p_keep THEN
            EXECUTE format('DROP TABLE %I', v_child.relname);
            v_dropped := v_dropped + 1;
        END IF;
    END LOOP;
    RETURN v_dropped;
END;
$$;

-- ─────────── ShedLock (서버 여러 대일 때 예약 작업 중복 실행 막기) ───────────
-- 표 모양은 ShedLock 문서의 PostgreSQL 예시 그대로입니다.
-- 이 표만 timestamp(시간대 없음): ShedLock 이 usingDbTime() 일 때 UTC 값을 직접 넣기 때문.
CREATE TABLE shedlock (
    name       varchar(64)  PRIMARY KEY,
    lock_until timestamp    NOT NULL,
    locked_at  timestamp    NOT NULL,
    locked_by  varchar(255) NOT NULL
);
