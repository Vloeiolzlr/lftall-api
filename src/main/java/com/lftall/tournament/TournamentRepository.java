package com.lftall.tournament;

import static com.lftall.common.db.Jdbc.instant;
import static com.lftall.common.db.Jdbc.ts;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.common.ListSort;
import com.lftall.common.ReviewStatus;

import tools.jackson.databind.json.JsonMapper;

/**
 * 대회 게시판 = tournaments 표 (#146).
 * 상태: PENDING(승인 대기) → APPROVED(공개) 또는 REJECTED(반려, 사유 필수).
 * 공개 목록은 APPROVED + 안 숨긴 글만. 신청 마감이 지났거나 취소한 글은 "마감"으로 뒤에
 * 이미지는 images(jsonb, V36)에 주소 배열로. 옛 poster_url 에는 첫 장을 같이 씀 (옛 서버 · 안 쓰는 파일 정리용)
 */
@Repository
public class TournamentRepository {

	/** 표 한 줄 */
	record Row(UUID id, UUID userId, String badge, String title, String game, String gameName, String hostName,
			String sourceUrl, String signupUrl, Instant signupEndsAt, Instant startsAt, Instant endsAt, String prize,
			String conditions, String body, String posterUrl, ReviewStatus status, String rejectReason, Instant reviewedAt,
			Instant editedAt, Instant firstApprovedAt, Instant canceledAt, Instant hiddenAt, String hiddenReason,
			Instant createdAt, Instant updatedAt, List<String> images, String organizerName, String sponsorName) {

		/** 대표 이미지 = 첫 장 */
		String cover() {
			return images.isEmpty() ? null : images.getFirst();
		}

		boolean closed(Instant now) {
			return canceledAt != null || !signupEndsAt.isAfter(now);
		}

		boolean visible() {
			return status == ReviewStatus.APPROVED && hiddenAt == null;
		}
	}

	/** 저장할 칸 (검사 · 정리 끝난 값). images = 0~3장, 순서대로 */
	record Fields(String title, String game, String gameName, String hostName, String sourceUrl, String signupUrl,
			Instant signupEndsAt, Instant startsAt, Instant endsAt, String prize, String conditions, String body,
			List<String> images, String organizerName, String sponsorName) {

		String cover() {
			return images.isEmpty() ? null : images.getFirst();
		}
	}

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final JdbcTemplate jdbc;

	public TournamentRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	// ─────────── 등록 · 수정 ───────────

	/** approved 면 바로 승인 (관리자가 올린 글) */
	public UUID insert(UUID userId, String badge, Fields f, boolean approved) {
		return jdbc.queryForObject("""
				INSERT INTO tournaments (user_id, badge, title, game, game_name, host_name, source_url, signup_url,
				                         signup_ends_at, starts_at, ends_at, prize, conditions, body, poster_url,
				                         images, status, reviewed_at, first_approved_at, organizer_name, sponsor_name)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?,
				        CASE WHEN ? THEN now() END, CASE WHEN ? THEN now() END, ?, ?)
				RETURNING id""", UUID.class, userId, badge, f.title(), f.game(), f.gameName(), f.hostName(),
				f.sourceUrl(), f.signupUrl(), ts(f.signupEndsAt()), ts(f.startsAt()), ts(f.endsAt()), f.prize(),
				f.conditions(), f.body(), f.cover(), json(f.images()), (approved ? ReviewStatus.APPROVED : ReviewStatus.PENDING).name(), approved, approved,
				f.organizerName(), f.sponsorName());
	}

	/** 등록자 수정 — status · edited_at 은 서비스가 정한 값. PENDING 으로 가면 반려 사유는 지움 */
	public void update(UUID id, Fields f, ReviewStatus status, Instant editedAt) {
		jdbc.update("""
				UPDATE tournaments SET title = ?, game = ?, game_name = ?, host_name = ?, source_url = ?,
				       signup_url = ?, signup_ends_at = ?, starts_at = ?, ends_at = ?, prize = ?, conditions = ?,
				       body = ?, poster_url = ?, images = ?::jsonb, status = ?, edited_at = ?,
				       reject_reason = CASE WHEN ? = 'PENDING' THEN NULL ELSE reject_reason END,
				       organizer_name = ?, sponsor_name = ?
				WHERE id = ?""", f.title(), f.game(), f.gameName(), f.hostName(), f.sourceUrl(), f.signupUrl(),
				ts(f.signupEndsAt()), ts(f.startsAt()), ts(f.endsAt()), f.prize(), f.conditions(), f.body(),
				f.cover(), json(f.images()), status.name(), ts(editedAt), status.name(), f.organizerName(), f.sponsorName(), id);
	}

	/** 등록자 "대회 취소" — 이미 취소면 그대로 */
	public void cancel(UUID id) {
		jdbc.update("UPDATE tournaments SET canceled_at = coalesce(canceled_at, now()) WHERE id = ?", id);
	}

	// ─────────── 읽기 ───────────

	public Optional<Row> find(UUID id) {
		return jdbc.query("SELECT * FROM tournaments WHERE id = ?", TournamentRepository::row, id).stream()
			.findFirst();
	}

	/** 올린 사람의 지금 이름 (#165) — 탈퇴 대기 · 삭제된 계정이면 없음 */
	public Optional<String> posterName(UUID userId) {
		return jdbc.queryForList("SELECT display_name FROM users WHERE id = ? AND status IN ('ACTIVE', 'SUSPENDED')",
				String.class, userId).stream().findFirst();
	}

	/** 조회수 +1 (updated_at 은 안 바뀜 — V39 트리거) */
	public void addView(UUID id) {
		jdbc.update("UPDATE tournaments SET views = views + 1 WHERE id = ?", id);
	}

	/** 하루 등록 제한용 — since 이후 올린 글 수 */
	public long countSince(UUID userId, Instant since) {
		return jdbc.queryForObject("SELECT count(*) FROM tournaments WHERE user_id = ? AND created_at > ?",
				Long.class, userId, ts(since));
	}

	/**
	 * 공개 목록 — 어떤 정렬이든 모집 중(신청 마감 전 · 취소 아님)이 먼저. 그다음
	 * 기본 = 모집 중은 마감 가까운 순, 마감 · 취소 글은 최근 마감 순 · LATEST = 최근 등록순 · POPULAR = 조회수순(같으면 최근 등록순).
	 * badge · game 은 코드, null 이면 전체. openOnly = 마감 제외
	 */
	public List<Row> list(String badge, String game, boolean openOnly, ListSort sort, int offset, int limit) {
		var sql = new StringBuilder("SELECT * FROM tournaments WHERE status = 'APPROVED' AND hidden_at IS NULL");
		List<Object> args = new ArrayList<>();
		where(sql, args, badge, game, openOnly);
		String then = switch (sort) {
			case LATEST -> "created_at DESC, id DESC";
			case POPULAR -> "views DESC, created_at DESC, id DESC";
			case DEFAULT -> """
					CASE WHEN canceled_at IS NULL AND signup_ends_at > now() THEN signup_ends_at END ASC,
					         signup_ends_at DESC, id DESC""";
		};
		sql.append(" ORDER BY (canceled_at IS NULL AND signup_ends_at > now()) DESC, ").append(then)
			.append(" OFFSET ? LIMIT ?");
		args.add(offset);
		args.add(limit);
		return jdbc.query(sql.toString(), TournamentRepository::row, args.toArray());
	}

	public long count(String badge, String game, boolean openOnly) {
		var sql = new StringBuilder(
				"SELECT count(*) FROM tournaments WHERE status = 'APPROVED' AND hidden_at IS NULL");
		List<Object> args = new ArrayList<>();
		where(sql, args, badge, game, openOnly);
		return jdbc.queryForObject(sql.toString(), Long.class, args.toArray());
	}

	/** 내가 올린 글 — 최근 등록순 */
	public List<Row> mine(UUID userId) {
		return jdbc.query("SELECT * FROM tournaments WHERE user_id = ? ORDER BY created_at DESC",
				TournamentRepository::row, userId);
	}

	/** 직접 올린 공개 업로드인지 (포스터) */
	public boolean ownsPublicUpload(UUID userId, String storageKey) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM uploads
				               WHERE owner_user_id = ? AND purpose = 'TOURNAMENT_POSTER' AND storage_key = ?
				                 AND NOT is_private)""", Boolean.class, userId, storageKey));
	}

	// ─────────── 관리자 ───────────

	/** 관리자 목록 한 줄 = 글 + 등록자 이름 · 지금 역할 */
	record AdminRow(Row t, String posterName, String posterRole) {
	}

	/**
	 * 관리자 목록 (최대 limit). status: PENDING(오래된 순) · APPROVED · REJECTED · EDITED(승인 뒤 수정됨) ·
	 * HIDDEN · null(전체), PENDING 말고는 최근 등록순
	 */
	public List<AdminRow> adminList(String status, int limit) {
		String where = switch (status == null ? "" : status) {
			case "PENDING" -> "WHERE t.status = 'PENDING'";
			case "APPROVED" -> "WHERE t.status = 'APPROVED'";
			case "REJECTED" -> "WHERE t.status = 'REJECTED'";
			case "EDITED" -> "WHERE t.edited_at IS NOT NULL";
			case "HIDDEN" -> "WHERE t.hidden_at IS NOT NULL";
			default -> "";
		};
		String order = "PENDING".equals(status) ? "t.created_at ASC" : "t.created_at DESC";
		return jdbc.query("SELECT t.*, u.display_name AS poster_name, u.role AS poster_role FROM tournaments t "
				+ "JOIN users u ON u.id = t.user_id " + where + " ORDER BY " + order + " LIMIT ?",
				(rs, i) -> new AdminRow(row(rs, i), rs.getString("poster_name"), rs.getString("poster_role")), limit);
	}

	/** 처리 전 잠금 */
	public Optional<Row> lock(UUID id) {
		return jdbc.query("SELECT * FROM tournaments WHERE id = ? FOR UPDATE", TournamentRepository::row, id).stream()
			.findFirst();
	}

	/** 승인 (대기 · 반려 → 공개). 처음 승인이면 first_approved_at → 디스코드 공지 대상 */
	public void approve(UUID id) {
		jdbc.update("""
				UPDATE tournaments SET status = 'APPROVED', reject_reason = NULL, edited_at = NULL, reviewed_at = now(),
				       first_approved_at = coalesce(first_approved_at, now())
				WHERE id = ?""", id);
	}

	/** 승인 뒤 수정 확인 (수정됨 표시 끄기) */
	public void clearEdited(UUID id) {
		jdbc.update("UPDATE tournaments SET edited_at = NULL, reviewed_at = now() WHERE id = ?", id);
	}

	public void reject(UUID id, String reason) {
		jdbc.update("""
				UPDATE tournaments SET status = 'REJECTED', reject_reason = ?, edited_at = NULL, reviewed_at = now()
				WHERE id = ?""", reason, id);
	}

	public void hide(UUID id, String reason) {
		jdbc.update("UPDATE tournaments SET hidden_at = now(), hidden_reason = ? WHERE id = ?", reason, id);
	}

	public void unhide(UUID id) {
		jdbc.update("UPDATE tournaments SET hidden_at = NULL, hidden_reason = NULL WHERE id = ?", id);
	}

	public void delete(UUID id) {
		jdbc.update("DELETE FROM tournaments WHERE id = ?", id);
	}

	/**
	 * 원문 링크가 같은 공개 글(승인 · 안 숨김) 하나 — 같은 대회를 두 번 공개하지 않게 (#150).
	 * 비교는 TournamentTipRepository.norm (앞뒤 공백 · 끝 / 빼고 대소문자 무시), exceptId 는 빼고 봄
	 */
	public Optional<Row> publicWithSource(String sourceUrl, UUID exceptId) {
		String n = TournamentTipRepository.norm("source_url");
		return jdbc.query("SELECT * FROM tournaments WHERE status = 'APPROVED' AND hidden_at IS NULL AND " + n
				+ " = lower(rtrim(btrim(?), '/')) AND id IS DISTINCT FROM ? ORDER BY created_at LIMIT 1",
				TournamentRepository::row, sourceUrl, exceptId).stream().findFirst();
	}

	/** 활성 관리자 회원 id (대회 확인 DM) */
	public List<UUID> adminUserIds() {
		return jdbc.queryForList(
				"SELECT user_id FROM admin_accounts WHERE status = 'ACTIVE' AND user_id IS NOT NULL", UUID.class);
	}

	// ─────────── 도우미 ───────────

	private static void where(StringBuilder sql, List<Object> args, String badge, String game, boolean openOnly) {
		if (badge != null) {
			sql.append(" AND badge = ?");
			args.add(badge);
		}
		if (game != null) {
			sql.append(" AND game = ?");
			args.add(game);
		}
		if (openOnly) {
			sql.append(" AND canceled_at IS NULL AND signup_ends_at > now()");
		}
	}

	private static Row row(ResultSet rs, int i) throws SQLException {
		return new Row(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class), rs.getString("badge"),
				rs.getString("title"), rs.getString("game"), rs.getString("game_name"), rs.getString("host_name"),
				rs.getString("source_url"), rs.getString("signup_url"), instant(rs, "signup_ends_at"),
				instant(rs, "starts_at"), instant(rs, "ends_at"), rs.getString("prize"), rs.getString("conditions"),
				rs.getString("body"), rs.getString("poster_url"), ReviewStatus.valueOf(rs.getString("status")),
				rs.getString("reject_reason"), instant(rs, "reviewed_at"), instant(rs, "edited_at"),
				instant(rs, "first_approved_at"), instant(rs, "canceled_at"), instant(rs, "hidden_at"),
				rs.getString("hidden_reason"), instant(rs, "created_at"), instant(rs, "updated_at"),
				images(rs.getString("images")), rs.getString("organizer_name"), rs.getString("sponsor_name"));
	}

	private static List<String> images(String json) {
		return json == null ? List.of() : List.of(JSON.readValue(json, String[].class));
	}

	private static String json(List<String> images) {
		return JSON.writeValueAsString(images);
	}

	// ─────────── 디스코드 채널 공지 (#217) ───────────

	/** 디스코드 채널에 아직 안 올린 승인된 대회 (하루 안), 오래된 것부터 limit 개 — TournamentAnnounceJob */
	public List<TournamentAnnounceJob.Row> announceDue(int limit) {
		return jdbc.query("""
				SELECT id, badge, title, game, game_name, host_name, signup_ends_at, starts_at, prize, first_approved_at,
				       organizer_name
				  FROM tournaments
				 WHERE discord_posted_at IS NULL AND first_approved_at IS NOT NULL
				   AND first_approved_at > now() - interval '1 day'
				   AND status = 'APPROVED' AND hidden_at IS NULL AND canceled_at IS NULL AND signup_ends_at > now()
				 ORDER BY first_approved_at
				 LIMIT ?""", (rs, i) -> new TournamentAnnounceJob.Row(rs.getObject("id", UUID.class), rs.getString("badge"),
				rs.getString("title"), rs.getString("game"), rs.getString("game_name"), rs.getString("host_name"),
				rs.getTimestamp("signup_ends_at").toInstant(),
				rs.getTimestamp("starts_at") == null ? null : rs.getTimestamp("starts_at").toInstant(),
				rs.getString("prize"), rs.getTimestamp("first_approved_at").toInstant(), rs.getString("organizer_name")),
				limit);
	}

	/** 디스코드 채널에 올렸다고 표시 */
	public void markAnnounced(UUID id) {
		jdbc.update("UPDATE tournaments SET discord_posted_at = now() WHERE id = ?", id);
	}

}
