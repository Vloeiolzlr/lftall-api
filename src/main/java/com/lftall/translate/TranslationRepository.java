package com.lftall.translate;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.YearMonth;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** AI 번역 표 (V52 content_translations · translation_queue · translation_usage) */
@Repository
public class TranslationRepository {

	/** 번역 대상 종류 */
	public enum Target {
		POSTING, PLAYER, ORG
	}

	/** 줄에 선 대상 하나 */
	public record Queued(Target type, UUID id, Instant queuedAt, int attempts) {
	}

	/** 저장된 번역본. texts · hashes = 칸 이름 → 번역문 · 원문 해시 */
	public record Stored(Map<String, String> texts, Map<String, String> hashes, String model, Instant updatedAt) {
	}

	/** 한 달 사용량 */
	public record Usage(long inputTokens, long outputTokens, long costMicros, long chars, Instant cappedAt) {
	}

	private static final TypeReference<Map<String, String>> MAP = new TypeReference<>() {
	};

	private final JdbcTemplate jdbc;
	private final JsonMapper json;

	public TranslationRepository(JdbcTemplate jdbc, JsonMapper json) {
		this.jdbc = jdbc;
		this.json = json;
	}

	// ─────────── 줄 ───────────

	/** 줄에 넣기. 이미 있으면 시각만 새로 (바로 다시 시도) */
	public void enqueue(Target type, UUID id) {
		jdbc.update("""
				INSERT INTO translation_queue (target_type, target_id) VALUES (?, ?)
				ON CONFLICT (target_type, target_id)
				DO UPDATE SET queued_at = now(), attempts = 0, next_try_at = now()""", type.name(), id);
	}

	/** 지금 시도할 차례인 것 n 개 (오래된 순) */
	public List<Queued> due(int n) {
		return jdbc.query("""
				SELECT target_type, target_id, queued_at, attempts FROM translation_queue
				 WHERE next_try_at <= now() ORDER BY queued_at LIMIT ?""",
				(rs, i) -> new Queued(Target.valueOf(rs.getString(1)), rs.getObject(2, UUID.class),
						rs.getTimestamp(3).toInstant(), rs.getInt(4)),
				n);
	}

	/** 끝난 줄 지우기. 그사이 다시 저장돼 queued_at 이 바뀌었으면 남겨 둠 (새 원문으로 한 번 더) */
	public void done(Queued q) {
		jdbc.update("DELETE FROM translation_queue WHERE target_type = ? AND target_id = ? AND queued_at = ?",
				q.type().name(), q.id(), Timestamp.from(q.queuedAt()));
	}

	/** 실패: 몇 분 뒤 다시 */
	public void retryLater(Queued q, int minutes) {
		jdbc.update("""
				UPDATE translation_queue SET attempts = attempts + 1, next_try_at = now() + make_interval(mins => ?)
				 WHERE target_type = ? AND target_id = ?""", minutes, q.type().name(), q.id());
	}

	public int queueSize() {
		Integer n = jdbc.queryForObject("SELECT count(*) FROM translation_queue", Integer.class);
		return n == null ? 0 : n;
	}

	/** 한 번 넘게 실패해서 다시 기다리는 줄 수 (관리자 서버 상태 #203) */
	public int retryingCount() {
		Integer n = jdbc.queryForObject("SELECT count(*) FROM translation_queue WHERE attempts > 0", Integer.class);
		return n == null ? 0 : n;
	}

	// ─────────── 번역본 ───────────

	public Optional<Stored> find(Target type, UUID id, String lang) {
		return jdbc.query("""
				SELECT texts::text, hashes::text, model, updated_at FROM content_translations
				 WHERE target_type = ? AND target_id = ? AND lang = ?""",
				(rs, i) -> new Stored(map(rs.getString(1)), map(rs.getString(2)), rs.getString(3),
						rs.getTimestamp(4).toInstant()),
				type.name(), id, lang).stream().findFirst();
	}

	/** 목록용: 여러 대상의 번역문만 (없는 대상은 빠짐) */
	public Map<UUID, Map<String, String>> texts(Target type, Collection<UUID> ids, String lang) {
		Map<UUID, Map<String, String>> out = new HashMap<>();
		if (ids.isEmpty()) {
			return out;
		}
		jdbc.query("""
				SELECT target_id, texts::text FROM content_translations
				 WHERE target_type = ? AND lang = ? AND target_id = ANY (?)""",
				rs -> {
					out.put(rs.getObject(1, UUID.class), map(rs.getString(2)));
				}, type.name(), lang, ids.toArray(UUID[]::new));
		return out;
	}

	public void save(Target type, UUID id, String lang, Map<String, String> texts, Map<String, String> hashes,
			String model) {
		jdbc.update("""
				INSERT INTO content_translations (target_type, target_id, lang, texts, hashes, model)
				VALUES (?, ?, ?, ?::jsonb, ?::jsonb, ?)
				ON CONFLICT (target_type, target_id, lang)
				DO UPDATE SET texts = EXCLUDED.texts, hashes = EXCLUDED.hashes, model = EXCLUDED.model, updated_at = now()""",
				type.name(), id, lang, json.writeValueAsString(texts), json.writeValueAsString(hashes), model);
	}

	/** 종류별 번역본 수 (없는 종류는 0) */
	public Map<Target, Long> countByType(String lang) {
		Map<Target, Long> out = new EnumMap<>(Target.class);
		for (Target t : Target.values()) {
			out.put(t, 0L);
		}
		jdbc.query("SELECT target_type, count(*) FROM content_translations WHERE lang = ? GROUP BY target_type",
				rs -> {
					out.put(Target.valueOf(rs.getString(1)), rs.getLong(2));
				}, lang);
		return out;
	}

	/** 마지막으로 번역본을 저장한 때 (없으면 null) */
	public Instant lastTranslatedAt(String lang) {
		Timestamp t = jdbc.queryForObject("SELECT max(updated_at) FROM content_translations WHERE lang = ?",
				Timestamp.class, lang);
		return t == null ? null : t.toInstant();
	}

	/** 번역을 끄거나 글이 없어졌을 때 */
	public void delete(Target type, UUID id) {
		jdbc.update("DELETE FROM content_translations WHERE target_type = ? AND target_id = ?", type.name(), id);
		jdbc.update("DELETE FROM translation_queue WHERE target_type = ? AND target_id = ?", type.name(), id);
	}

	// ─────────── 정리 · 채우기 ───────────

	/**
	 * 번역본이 없는 대상을 줄에 넣음: 목록에 나오는 선수 프로필 · 번역 켠 공고 · 번역 켠 공고가 있는 구단.
	 * 기능을 켜기 전에 있던 프로필(처음 한 번)과, 저장 말고 다른 길로 공개된 글을 채움. 넣은 수
	 */
	public int enqueueMissing() {
		return jdbc.update("""
				INSERT INTO translation_queue (target_type, target_id)
				SELECT 'PLAYER', p.id FROM player_profiles p
				 WHERE p.listed AND p.hidden_at IS NULL
				   AND (coalesce(p.bio, '') <> '' OR coalesce(p.staff_note, '') <> '' OR p.awards <> '[]' OR p.team_history <> '[]')
				   AND NOT EXISTS (SELECT 1 FROM content_translations t WHERE t.target_type = 'PLAYER' AND t.target_id = p.id)
				UNION ALL
				SELECT 'POSTING', p.id FROM postings p
				 WHERE p.translate_en AND p.hidden_at IS NULL
				   AND NOT EXISTS (SELECT 1 FROM content_translations t WHERE t.target_type = 'POSTING' AND t.target_id = p.id)
				UNION ALL
				SELECT 'ORG', o.id FROM orgs o
				 WHERE o.hidden_at IS NULL AND coalesce(o.intro, '') <> ''
				   AND EXISTS (SELECT 1 FROM postings p WHERE p.org_id = o.id AND p.translate_en AND p.hidden_at IS NULL)
				   AND NOT EXISTS (SELECT 1 FROM content_translations t WHERE t.target_type = 'ORG' AND t.target_id = o.id)
				ON CONFLICT (target_type, target_id) DO NOTHING""");
	}

	/** 원글이 없어진 번역본 지우기 (관리자 삭제 · 탈퇴 정리 · 넘겨주기로 지워진 프로필). 지운 수 */
	public int deleteOrphans() {
		return jdbc.update("""
				DELETE FROM content_translations t
				 WHERE (t.target_type = 'POSTING' AND NOT EXISTS (SELECT 1 FROM postings p WHERE p.id = t.target_id AND p.translate_en))
				    OR (t.target_type = 'PLAYER' AND NOT EXISTS (SELECT 1 FROM player_profiles p WHERE p.id = t.target_id))
				    OR (t.target_type = 'ORG' AND NOT EXISTS (SELECT 1 FROM orgs o WHERE o.id = t.target_id))""");
	}

	// ─────────── 사용량 ───────────

	public Usage usage(YearMonth month) {
		return jdbc.query("""
				SELECT input_tokens, output_tokens, cost_micros, chars, capped_at FROM translation_usage WHERE month = ?""",
				(rs, i) -> new Usage(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4),
						rs.getTimestamp(5) == null ? null : rs.getTimestamp(5).toInstant()),
				day(month)).stream().findFirst().orElse(new Usage(0, 0, 0, 0, null));
	}

	public void addUsage(YearMonth month, long inputTokens, long outputTokens, long costMicros, long chars) {
		jdbc.update("""
				INSERT INTO translation_usage (month, input_tokens, output_tokens, cost_micros, chars)
				VALUES (?, ?, ?, ?, ?)
				ON CONFLICT (month) DO UPDATE SET
				  input_tokens  = translation_usage.input_tokens + EXCLUDED.input_tokens,
				  output_tokens = translation_usage.output_tokens + EXCLUDED.output_tokens,
				  cost_micros   = translation_usage.cost_micros + EXCLUDED.cost_micros,
				  chars         = translation_usage.chars + EXCLUDED.chars,
				  updated_at    = now()""",
				day(month), inputTokens, outputTokens, costMicros, chars);
	}

	/** 그달 처음 상한에 걸렸으면 true (알림은 이때 한 번만) */
	public boolean markCapped(YearMonth month) {
		jdbc.update("INSERT INTO translation_usage (month) VALUES (?) ON CONFLICT (month) DO NOTHING", day(month));
		return jdbc.update("UPDATE translation_usage SET capped_at = now() WHERE month = ? AND capped_at IS NULL",
				day(month)) == 1;
	}

	private Map<String, String> map(String v) {
		return v == null ? new LinkedHashMap<>() : new LinkedHashMap<>(json.readValue(v, MAP));
	}

	private static Date day(YearMonth m) {
		return Date.valueOf(m.atDay(1));
	}

	// ─────────── 번역할 원문 (ContentSources, #217) ───────────

	/** 공고 원문 — 번역 켜짐 · 안 숨김 (공고 · 구단) 일 때만 */
	record PostingText(String title, String employmentDetail, String sectionsJson) {
	}

	/** 선수 프로필 원문 — 목록에 나옴 · 안 숨김일 때만 */
	record PlayerText(String bio, String staffNote, String awardsJson, String teamHistoryJson) {
	}

	/** 구단 원문 — 안 숨김 + 번역 켜진 공고가 있을 때만 */
	record OrgText(String intro, String sectionsJson) {
	}

	public Optional<PostingText> postingText(UUID id) {
		return jdbc.query("""
				SELECT p.title, p.employment_detail, p.sections::text FROM postings p JOIN orgs o ON o.id = p.org_id
				 WHERE p.id = ? AND p.translate_en AND p.hidden_at IS NULL AND o.hidden_at IS NULL""",
				(rs, i) -> new PostingText(rs.getString(1), rs.getString(2), rs.getString(3)), id).stream().findFirst();
	}

	public Optional<PlayerText> playerText(UUID id) {
		return jdbc.query("""
				SELECT bio, staff_note, awards::text, team_history::text FROM player_profiles
				 WHERE id = ? AND listed AND hidden_at IS NULL""",
				(rs, i) -> new PlayerText(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)), id)
				.stream().findFirst();
	}

	public Optional<OrgText> orgText(UUID id) {
		return jdbc.query("""
				SELECT o.intro, o.sections::text FROM orgs o
				 WHERE o.id = ? AND o.hidden_at IS NULL
				   AND exists (SELECT 1 FROM postings p WHERE p.org_id = o.id AND p.translate_en AND p.hidden_at IS NULL)""",
				(rs, i) -> new OrgText(rs.getString(1), rs.getString(2)), id).stream().findFirst();
	}

}
