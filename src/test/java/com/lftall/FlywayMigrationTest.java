package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

// Flyway 가 V 파일을 전부 적용했는지, 공통 함수가 규칙대로 동작하는지 확인합니다.
// 각 테스트는 @Transactional 이라 끝나면 되돌려집니다 (테스트용 표 · 행이 남지 않음).
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@Transactional
class FlywayMigrationTest {

	@Autowired
	JdbcTemplate jdbc;

	@Test
	void 마이그레이션이_모두_성공한다() {
		List<String> versions = jdbc.queryForList(
				"SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank", String.class);
		assertThat(versions).contains("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14", "15", "16", "17", "18", "19", "20", "30");
	}

	@Test
	void 회원_id는_uuidv7_이메일은_대소문자_무시_유일() {
		String id = jdbc.queryForObject(
				"INSERT INTO users (email, role, display_name) VALUES ('Sora@Gmail.com', 'PLAYER', 'Sora') RETURNING id::text",
				String.class);
		assertThat(id).matches("[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[0-9a-f]{4}-[0-9a-f]{12}");

		assertThatThrownBy(() -> jdbc.update(
				"INSERT INTO users (email, role, display_name) VALUES ('sora@gmail.COM', 'PLAYER', 'Sora2')"))
				.isInstanceOf(DuplicateKeyException.class);
	}

	@Test
	void 월별_파티션을_만들고_오래된_것만_지운다() {
		jdbc.execute("CREATE TABLE t_part (id uuid DEFAULT uuidv7(), created_at timestamptz NOT NULL) "
				+ "PARTITION BY RANGE (created_at)");
		// 이번 달 + 2달 = 3개, 두 번 불러도 더 안 만듦
		assertThat(jdbc.queryForObject("SELECT ensure_monthly_partitions('t_part', 2, 'fillfactor=90')", Integer.class))
				.isEqualTo(3);
		assertThat(jdbc.queryForObject("SELECT ensure_monthly_partitions('t_part', 2)", Integer.class))
				.isZero();

		// 아주 오래된 달 하나를 넣고 90일 기준으로 지우면 그것만 사라짐
		jdbc.execute("CREATE TABLE t_part_2000_01 PARTITION OF t_part "
				+ "FOR VALUES FROM ('2000-01-01 00:00Z') TO ('2000-02-01 00:00Z')");
		assertThat(jdbc.queryForObject("SELECT drop_old_partitions('t_part', interval '90 days')", Integer.class))
				.isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_inherits WHERE inhparent = 't_part'::regclass",
				Integer.class)).isEqualTo(3);
	}

	@Test
	void 처리_기록_파티션은_지울_수_없다() {
		assertThatThrownBy(() -> jdbc.queryForObject(
				"SELECT drop_old_partitions('audit_log', interval '1 day')", Integer.class))
				.isInstanceOf(DataAccessException.class)
				.rootCause().hasMessageContaining("must never be dropped");
	}

	@Test
	void 같은_공고에_두_번_지원할_수_없다() {
		String posting = posting();
		String player = user("player@test.com", "PLAYER");
		apply(posting, player);

		assertThatThrownBy(() -> apply(posting, player))
				.isInstanceOf(DuplicateKeyException.class);
	}

	@Test
	void 공고를_지우면_지원도_같이_지워진다() {
		String posting = posting();
		apply(posting, user("player@test.com", "PLAYER"));

		jdbc.update("DELETE FROM postings WHERE id = ?::uuid", posting);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM applications", Integer.class)).isZero();
	}

	@Test
	void 한_사람은_게임마다_클랜_1곳() {
		String player = user("player@test.com", "PLAYER");
		joinTeam(team(clan("BSB", "lead1@test.com"), "OW2"), player);

		String otherOwTeam = team(clan("SLD", "lead2@test.com"), "OW2");
		assertThatThrownBy(() -> joinTeam(otherOwTeam, player))
				.isInstanceOf(DuplicateKeyException.class);
	}

	@Test
	void 클랜에서_내보내면_팀_명단에서도_빠진다() {
		String player = user("player@test.com", "PLAYER");
		joinTeam(team(clan("BSB", "lead1@test.com"), "OW2"), player);

		jdbc.update("DELETE FROM clan_members WHERE user_id = ?::uuid", player);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM clan_team_members", Integer.class)).isZero();
	}

	@Test
	void 알림은_이번_달부터_월별_파티션에_들어간다() {
		List<String> parts = jdbc.queryForList("""
				SELECT c.relname FROM pg_inherits i JOIN pg_class c ON c.oid = i.inhrelid
				WHERE i.inhparent = 'notifications'::regclass ORDER BY 1""", String.class);
		assertThat(parts).hasSizeGreaterThanOrEqualTo(4);

		jdbc.update("""
				INSERT INTO notifications (user_id, kind, title, href, cta)
				VALUES (?::uuid, 'APPLY', '새 신청', '/inbox?id=r1', '신청함에서 보기')""",
				user("player@test.com", "PLAYER"));
		String part = jdbc.queryForObject("SELECT tableoid::regclass::text FROM notifications", String.class);
		assertThat(part).isEqualTo(parts.getFirst());
	}

	@Test
	void 같은_팀에_대기_중인_가입_신청은_하나() {
		String team = team(clan("BSB", "lead1@test.com"), "OW2");
		String player = user("player@test.com", "PLAYER");
		String join = """
				INSERT INTO requests (kind, from_user_id, to_clan_id, clan_team_id)
				SELECT 'JOIN', ?::uuid, clan_id, id FROM clan_teams WHERE id = ?::uuid""";
		jdbc.update(join, player, team);

		assertThatThrownBy(() -> jdbc.update(join, player, team))
				.isInstanceOf(DuplicateKeyException.class);
	}

	private String clan(String tag, String leaderEmail) {
		return jdbc.queryForObject("""
				INSERT INTO clans (tag, name, discord_server_id, leader_user_id)
				VALUES (?, ?, ?, ?::uuid) RETURNING id::text""",
				String.class, tag, tag + " clan", tag + "-server", user(leaderEmail, "PLAYER"));
	}

	private String team(String clan, String game) {
		return jdbc.queryForObject("""
				INSERT INTO clan_teams (clan_id, game, server, lead_user_id)
				SELECT id, ?, 'KR', leader_user_id FROM clans WHERE id = ?::uuid RETURNING id::text""",
				String.class, game, clan);
	}

	private void joinTeam(String team, String player) {
		jdbc.update("""
				INSERT INTO clan_members (clan_id, user_id)
				SELECT clan_id, ?::uuid FROM clan_teams WHERE id = ?::uuid ON CONFLICT DO NOTHING""", player, team);
		jdbc.update("""
				INSERT INTO clan_team_members (team_id, clan_id, game, user_id, position, tier)
				SELECT id, clan_id, game, ?::uuid, '탱커', '마스터' FROM clan_teams WHERE id = ?::uuid""", player, team);
	}

	private String user(String email, String role) {
		return jdbc.queryForObject("INSERT INTO users (email, role, display_name) VALUES (?, ?, 'test') RETURNING id::text",
				String.class, email, role);
	}

	private String posting() {
		String org = jdbc.queryForObject("INSERT INTO orgs (owner_user_id, name) VALUES (?::uuid, 'T1') RETURNING id::text",
				String.class, user("org@test.com", "ORG"));
		return jdbc.queryForObject("""
				INSERT INTO postings (org_id, title, game, position, employment_type, level, region, contact_email)
				VALUES (?::uuid, '메인탱커 영입', 'OW2', '탱커', '정규', 'PRO', 'KR', 'scout@t1.gg') RETURNING id::text""",
				String.class, org);
	}

	private void apply(String posting, String player) {
		jdbc.update("INSERT INTO applications (posting_id, player_user_id, snapshot) VALUES (?::uuid, ?::uuid, '{}')",
				posting, player);
	}

	@Test
	void 처리_기록은_수정할_수_없다() {
		audit();
		assertThatThrownBy(() -> jdbc.update("UPDATE audit_log SET note = '고침'"))
				.isInstanceOf(DataAccessException.class)
				.rootCause().hasMessageContaining("append-only");
	}

	@Test
	void 처리_기록은_삭제할_수_없다() {
		audit();
		assertThatThrownBy(() -> jdbc.update("DELETE FROM audit_log"))
				.isInstanceOf(DataAccessException.class)
				.rootCause().hasMessageContaining("append-only");
	}

	@Test
	void 처리_기록_파티션은_비울_수_없다() {
		String part = jdbc.queryForObject("""
				SELECT c.relname FROM pg_inherits i JOIN pg_class c ON c.oid = i.inhrelid
				WHERE i.inhparent = 'audit_log'::regclass ORDER BY 1 LIMIT 1""", String.class);
		assertThatThrownBy(() -> jdbc.execute("TRUNCATE " + part))
				.isInstanceOf(DataAccessException.class)
				.rootCause().hasMessageContaining("append-only");
	}

	private void audit() {
		jdbc.update("""
				INSERT INTO audit_log (actor_name, action, category, tone, target_label, note)
				VALUES ('운영자 민지', '승인', 'REVIEW', 'approve', 'T1 Overwatch', '서류 확인')""");
	}

	@Test
	void 예약_공지_알림_대기는_발송_시각이_있어야_한다() {
		jdbc.update("""
				INSERT INTO notices (kind, title, status, start_at, sent_at, send_pending)
				VALUES ('MAINT', '점검 예약', 'SCHEDULED', now() + interval '1 day', now() + interval '1 day', true)""");
		assertThatThrownBy(() -> jdbc.update("""
				INSERT INTO notices (kind, title, status, send_pending) VALUES ('MAINT', '잘못된 대기', 'DRAFT', true)"""))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	// 에러가 나면 그 트랜잭션은 더 못 쓰므로, 에러는 테스트마다 마지막에 한 번만 냅니다.
	@Test
	void reject_change_트리거가_수정을_막는다() {
		lockedTable();
		assertThatThrownBy(() -> jdbc.update("UPDATE t_log SET x = 2"))
				.isInstanceOf(DataAccessException.class)
				.rootCause().hasMessageContaining("append-only");
	}

	@Test
	void reject_change_트리거가_삭제를_막는다() {
		lockedTable();
		assertThatThrownBy(() -> jdbc.update("DELETE FROM t_log"))
				.isInstanceOf(DataAccessException.class)
				.rootCause().hasMessageContaining("append-only");
	}

	private void lockedTable() {
		jdbc.execute("CREATE TABLE t_log (x int)");
		jdbc.execute("CREATE TRIGGER t_log_lock BEFORE UPDATE OR DELETE ON t_log "
				+ "FOR EACH ROW EXECUTE FUNCTION reject_change()");
		jdbc.update("INSERT INTO t_log VALUES (1)");
	}

}
