package com.lftall.upload;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 업로드 기록 표 (uploads). 올리기 · 서명 URL (UploadService) 과 정리 작업 3개
 * (UnusedUploadPurgeJob · VerifyDocPurgeJob · ApplyAnswerPurgeJob) 의 SQL (#217).
 * 새 표 · 칸에 업로드 주소를 저장하게 되면 USED_IN 에 꼭 추가 (안 하면 쓰는 파일이 지워짐)
 */
@Repository
public class UploadRepository {

	/** 정리할 때가 된 업로드 고르는 조건 */
	public enum Due {
		/** 안 쓰는 공개 파일 */
		UNUSED,
		/** 보관 기간이 지난 구단 인증 서류 */
		VERIFY_DOC,
		/** 어느 지원에도 안 쓰인 지원서 파일 */
		APPLY_FILE
	}

	/** 업로드 주소가 들어갈 수 있는 칸 (표, 칸을 글자로). jsonb · 배열은 통째로 글자로 바꿔서 찾음 */
	static final List<String[]> USED_IN = List.of(
			new String[] { "player_profiles", "avatar_url" },
			new String[] { "player_profiles", "highlight_thumb_url" },
			new String[] { "orgs", "logo_url" },
			new String[] { "orgs", "sections::text" },
			new String[] { "postings", "sections::text" },
			new String[] { "applications", "snapshot::text" },
			new String[] { "clans", "logo_url" },
			new String[] { "clan_recruits", "image_url" },
			new String[] { "clan_recruits", "images::text" },
			new String[] { "clan_reviews", "teams::text" },
			new String[] { "requests", "payload::text" },
			new String[] { "clan_war_evidence", "screenshots::text" },
			new String[] { "report_cases", "snapshot::text" },
			new String[] { "banners", "image_url" },
			new String[] { "banners", "mobile_image_url" },
			new String[] { "notices", "body" },
			new String[] { "notices", "info::text" },
			new String[] { "tournaments", "poster_url" },
			new String[] { "tournaments", "images::text" },
			new String[] { "tournaments", "body" });

	/** 안 쓰는 공개 파일 (uploads u) — UnusedUploadPurgeJob */
	private static final String UNUSED_DUE = """
			NOT u.is_private
			   AND u.created_at < now() - interval '1 day'
			""" + USED_IN.stream()
			.map(t -> "   AND NOT EXISTS (SELECT 1 FROM " + t[0] + " x WHERE strpos(x." + t[1] + ", u.storage_key) > 0)\n")
			.collect(Collectors.joining());

	/** 보관 기간이 지난 구단 인증 서류 (uploads u) — VerifyDocPurgeJob */
	private static final String VERIFY_DOC_DUE = """
			u.purpose = 'VERIFY_DOC'
			   AND u.created_at < now() - interval '30 days'
			   AND NOT EXISTS (
			         SELECT 1
			           FROM org_verification_docs d
			           JOIN org_verifications v ON v.id = d.verification_id
			          WHERE d.upload_id = u.id
			            AND (v.decided_at IS NULL OR v.decided_at > now() - interval '30 days'))
			""";

	/** 어느 지원에도 안 쓰인 지원서 파일 (uploads u) — ApplyAnswerPurgeJob */
	private static final String APPLY_FILE_DUE = """
			u.purpose = 'APPLY_FILE'
			   AND u.created_at < now() - interval '1 day'
			   AND NOT EXISTS (
			         SELECT 1
			           FROM applications a
			           CROSS JOIN LATERAL jsonb_array_elements(a.answers) e
			           CROSS JOIN LATERAL jsonb_array_elements_text(e->'values') v
			          WHERE a.answers IS NOT NULL AND e->>'type' = 'FILE' AND right(v, 36) = u.id::text)
			""";

	private final JdbcTemplate jdbc;

	public UploadRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	private static String where(Due due) {
		return switch (due) {
			case UNUSED -> UNUSED_DUE;
			case VERIFY_DOC -> VERIFY_DOC_DUE;
			case APPLY_FILE -> APPLY_FILE_DUE;
		};
	}

	/** 새 업로드 줄 → id */
	public UUID insert(UUID ownerUserId, UploadPurpose purpose, String key, String contentType, long sizeBytes,
			Integer width, Integer height) {
		return insert(ownerUserId, null, purpose, key, contentType, sizeBytes, width, height);
	}

	/** 새 업로드 줄 → id. 비회원 지원서 파일(#231)은 ownerUserId 없이 guestIpHash 로 */
	public UUID insert(UUID ownerUserId, byte[] guestIpHash, UploadPurpose purpose, String key, String contentType,
			long sizeBytes, Integer width, Integer height) {
		return jdbc.queryForObject("""
				INSERT INTO uploads (owner_user_id, guest_ip_hash, purpose, storage_key, is_private, content_type, size_bytes, width, height)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
				RETURNING id""", UUID.class,
				ownerUserId, guestIpHash, purpose.name(), key, purpose.isPrivate(), contentType, sizeBytes, width, height);
	}

	/** 같은 IP(해시)가 최근 10분 · 24시간에 올린 비회원 파일 수 → { 10분, 하루 } (#231) */
	public int[] guestCounts(byte[] guestIpHash) {
		return jdbc.queryForObject("""
				SELECT count(*) FILTER (WHERE created_at > now() - interval '10 minutes') AS ten, count(*) AS day
				  FROM uploads
				 WHERE guest_ip_hash = ? AND created_at > now() - interval '1 day'""",
				(rs, i) -> new int[] { rs.getInt("ten"), rs.getInt("day") }, guestIpHash);
	}

	/** 이틀 지난 비회원 업로드의 IP 해시를 비움 (횟수 제한에만 씀, #231) */
	public int clearOldGuestHashes() {
		return jdbc.update("""
				UPDATE uploads SET guest_ip_hash = NULL
				 WHERE guest_ip_hash IS NOT NULL AND created_at < now() - interval '2 days'""");
	}

	/** 인증 서류 저장 이름 (비공개 VERIFY_DOC 만) */
	public Optional<String> verifyDocKey(UUID id) {
		return jdbc.query("SELECT storage_key FROM uploads WHERE id = ? AND is_private AND purpose = 'VERIFY_DOC'",
				(rs, i) -> rs.getString(1), id).stream().findFirst();
	}

	/** 지원서 파일 저장 이름 (APPLY_FILE 만) */
	public Optional<String> applyFileKey(UUID id) {
		return jdbc.query("SELECT storage_key FROM uploads WHERE id = ? AND purpose = 'APPLY_FILE'",
				(rs, i) -> rs.getString(1), id).stream().findFirst();
	}

	/** 이 회원이 이 용도로 올린 공개 파일인가 (저장 이름으로) */
	public boolean ownsPublic(UUID userId, UploadPurpose purpose, String storageKey) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM uploads
				               WHERE owner_user_id = ? AND purpose = ? AND storage_key = ? AND NOT is_private)""",
				Boolean.class, userId, purpose.name(), storageKey));
	}

	/** 이 회원이 이 용도로 올린 비공개 파일인가 (id 로) */
	public boolean ownsPrivate(UUID userId, UploadPurpose purpose, UUID uploadId) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM uploads
				               WHERE owner_user_id = ? AND purpose = ? AND id = ? AND is_private)""",
				Boolean.class, userId, purpose.name(), uploadId));
	}

	public boolean existsByKey(String key) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM uploads WHERE storage_key = ?)", Boolean.class, key));
	}

	/** 정리할 때가 된 업로드 id, 오래된 것부터 limit 개 */
	public List<UUID> dueIds(Due due, int limit) {
		return jdbc.queryForList("SELECT u.id FROM uploads u WHERE " + where(due) + " ORDER BY u.created_at LIMIT ?",
				UUID.class, limit);
	}

	/** 줄을 잠그고 아직 정리할 때인지 다시 확인 → 저장 이름 (그 사이 다시 쓰였으면 빈 값) */
	public Optional<String> lockIfDue(Due due, UUID id) {
		return jdbc.queryForList(
				"SELECT u.storage_key FROM uploads u WHERE u.id = ? AND " + where(due) + " FOR UPDATE OF u", String.class,
				id).stream().findFirst();
	}

	public int delete(UUID id) {
		return jdbc.update("DELETE FROM uploads WHERE id = ?", id);
	}

	/** 인증 신청에 붙은 서류 연결 */
	public void deleteVerifyDocLinks(UUID uploadId) {
		jdbc.update("DELETE FROM org_verification_docs WHERE upload_id = ?", uploadId);
	}

}
