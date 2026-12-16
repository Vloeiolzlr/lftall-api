package com.lftall.translate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.lftall.common.text.RichText;
import com.lftall.translate.TranslationRepository.Queued;
import com.lftall.translate.TranslationRepository.Stored;
import com.lftall.translate.TranslationRepository.Target;
import com.lftall.translate.TranslationRepository.Usage;
import com.lftall.translate.Translator.Result;
import com.lftall.translate.Translator.TranslateException;

/**
 * AI 번역 (#199). 글을 저장하면 {@link #enqueue} → {@link TranslationJob} 이 몇 초마다 {@link #runBatch}.
 * - 번역할 칸은 대상 종류마다 {@link Source} 가 알려 줌 (공고 · 선수 프로필 · 구단). 비어 있으면 번역본을 지움
 * - 칸마다 원문 SHA-256 을 저장 → 원문이 같은 칸은 다시 번역 안 함 (수정한 칸만 비용)
 * - 리치 텍스트는 번역 결과를 {@link RichText#safe} 로 한 번 더 정리
 * - 월 상한(달러, UTC 달): 넘으면 그달은 멈추고 줄은 남겨 둠 → 다음 달에 이어서. 처음 걸릴 때 #api-에러 알림 1번
 * - 실패: 잠깐 오류면 점점 늦게 다시 (최대 5번), 거절 · 형식 오류면 버림. 어느 쪽이든 원문은 그대로 보임
 */
@Service
public class TranslationService {

	/** 지금은 영어만 */
	public static final String EN = "en";

	/** 대상 종류마다 번역할 칸을 알려 주는 쪽 (공고 · 선수 · 구단 서비스가 구현) */
	public interface Source {

		Target target();

		/** 칸 이름 → 원문 (빈 칸은 빼고). 번역하면 안 되는 상태(삭제 · 숨김 · 번역 끔)면 Optional.empty() */
		Optional<Map<String, String>> fields(UUID id);

	}

	/**
	 * 관리자 서버 상태의 「AI 번역」 칸 (#203). 돈은 달러 × 1,000,000, 달은 UTC.
	 * status: OFF (키 없음) · CAPPED (이번 달 상한에 걸려 멈춤) · ON.
	 * queued = 번역을 기다리는 줄 수, retrying = 그중 한 번 넘게 실패해 다시 기다리는 수.
	 * translated = 종류별 번역본 수 (POSTING · PLAYER · ORG), lastTranslatedAt = 마지막 번역 저장 시각 (없으면 null)
	 */
	public record Overview(String status, String model, YearMonth month, long costMicros, long capMicros,
			long inputTokens, long outputTokens, long chars, Instant cappedAt, int queued, int retrying,
			Map<Target, Long> translated, Instant lastTranslatedAt) {
	}

	/** 한 차례 결과 (테스트 · 로그용) */
	public record BatchResult(int translated, int skipped, int failed, boolean capped) {
	}

	static final int BATCH = 5;
	static final int MAX_ATTEMPTS = 5;

	private static final Logger log = LoggerFactory.getLogger(TranslationService.class);

	private final TranslationRepository repo;
	private final Translator translator;
	private final Map<Target, Source> sources = new EnumMap<>(Target.class);
	private final long capMicros;
	private final Clock clock;

	public TranslationService(TranslationRepository repo, Translator translator, ObjectProvider<Source> sources,
			@Value("${lftall.translate.monthly-cap-usd:5}") double capUsd, Optional<Clock> clock) {
		this.repo = repo;
		this.translator = translator;
		sources.orderedStream().forEach(s -> this.sources.put(s.target(), s));
		this.capMicros = Math.round(capUsd * 1_000_000);
		this.clock = clock.orElse(Clock.systemUTC());
	}

	public boolean enabled() {
		return translator.enabled();
	}

	/** 저장할 때 부름. 키가 없어도 줄에는 넣음 (나중에 키를 넣으면 그때 번역) */
	public void enqueue(Target type, UUID id) {
		repo.enqueue(type, id);
	}

	/** 번역을 끄거나 글이 없어졌을 때 */
	public void remove(Target type, UUID id) {
		repo.delete(type, id);
	}

	/** 화면용 번역문 (없으면 빈 맵) */
	public Map<String, String> texts(Target type, UUID id) {
		return repo.find(type, id, EN).map(Stored::texts).orElse(Map.of());
	}

	/** 목록용 번역문 */
	public Map<UUID, Map<String, String>> texts(Target type, Collection<UUID> ids) {
		return repo.texts(type, ids, EN);
	}

	/** 응답에 붙일 번역본 (없으면 null) */
	public Translated.Translation translation(Target type, UUID id) {
		Map<String, String> t = texts(type, id);
		return t.isEmpty() ? null : new Translated.Translation(EN, true, t);
	}

	/** lang 이 영어면 번역본을 붙이고, 아니면 그대로 감쌈 */
	public <T> Translated<T> wrap(T value, String lang, Target type, UUID id) {
		return new Translated<>(value, Translated.wantsEn(lang) ? translation(type, id) : null);
	}

	/** 관리자 서버 상태용 (#203). 키 값은 절대 안 넣음 */
	public Overview overview() {
		YearMonth month = YearMonth.now(clock.withZone(ZoneOffset.UTC));
		Usage u = repo.usage(month);
		String status = !translator.enabled() ? "OFF" : u.costMicros() >= capMicros ? "CAPPED" : "ON";
		return new Overview(status, translator.model(), month, u.costMicros(), capMicros, u.inputTokens(),
				u.outputTokens(), u.chars(), u.cappedAt(), repo.queueSize(), repo.retryingCount(),
				repo.countByType(EN), repo.lastTranslatedAt(EN));
	}

	/** 한 차례: 줄에서 몇 개 꺼내 번역. 월 상한에 처음 걸리면 예외(→ #api-에러 알림) */
	public BatchResult runBatch() {
		if (!translator.enabled()) {
			return new BatchResult(0, 0, 0, false);
		}
		int translated = 0;
		int skipped = 0;
		int failed = 0;
		TranslateException fatal = null;
		for (Queued q : repo.due(BATCH)) {
			YearMonth month = YearMonth.now(clock.withZone(ZoneOffset.UTC));
			Usage used = repo.usage(month);
			if (used.costMicros() >= capMicros) {
				if (repo.markCapped(month)) {
					throw new IllegalStateException("AI 번역 월 상한($" + capMicros / 1_000_000.0 + ")에 걸려 "
							+ month + " 번역을 멈췄어요. 줄에 " + repo.queueSize() + "개 남음");
				}
				return new BatchResult(translated, skipped, failed, true);
			}
			try {
				if (one(q, month)) {
					translated++;
				} else {
					skipped++;
				}
				repo.done(q);
			} catch (TranslateException e) {
				failed++;
				if (e.retry() && q.attempts() + 1 < MAX_ATTEMPTS) {
					repo.retryLater(q, 5 << q.attempts()); // 5 · 10 · 20 · 40분
					log.warn("번역 실패, 나중에 다시: {} {} — {}", q.type(), q.id(), e.getMessage());
				} else {
					repo.done(q);
					log.warn("번역 포기: {} {} — {}", q.type(), q.id(), e.getMessage());
					if (!e.retry()) {
						fatal = e;
					}
				}
			}
		}
		if (fatal != null) {
			throw new IllegalStateException("AI 번역 실패 (원문은 그대로 보임): " + fatal.getMessage(), fatal);
		}
		return new BatchResult(translated, skipped, failed, false);
	}

	/** 대상 하나. 실제로 번역을 불렀으면 true */
	boolean one(Queued q, YearMonth month) {
		Source source = sources.get(q.type());
		Optional<Map<String, String>> now = source == null ? Optional.empty() : source.fields(q.id());
		if (now.isEmpty() || now.get().isEmpty()) {
			repo.delete(q.type(), q.id());
			return false;
		}
		Map<String, String> fields = now.get();
		Stored old = repo.find(q.type(), q.id(), EN).orElse(null);
		Map<String, String> hashes = new LinkedHashMap<>();
		Map<String, String> texts = new LinkedHashMap<>();
		Map<String, String> todo = new LinkedHashMap<>();
		for (Map.Entry<String, String> e : fields.entrySet()) {
			String h = hash(e.getValue());
			hashes.put(e.getKey(), h);
			if (old != null && h.equals(old.hashes().get(e.getKey())) && old.texts().containsKey(e.getKey())) {
				texts.put(e.getKey(), old.texts().get(e.getKey()));
			} else {
				todo.put(e.getKey(), e.getValue());
			}
		}
		if (todo.isEmpty()) {
			// 바뀐 칸 없음. 없어진 칸만 정리
			if (old != null && !old.hashes().keySet().equals(hashes.keySet())) {
				repo.save(q.type(), q.id(), EN, texts, hashes, old.model());
			}
			return false;
		}
		Result r = translator.translate(todo);
		long chars = todo.values().stream().mapToLong(String::length).sum();
		long cost = Math.round(r.inputTokens() * translator.inputPricePerMTok()
				+ r.outputTokens() * translator.outputPricePerMTok());
		repo.addUsage(month, r.inputTokens(), r.outputTokens(), cost, chars);
		for (Map.Entry<String, String> e : r.texts().entrySet()) {
			String src = todo.get(e.getKey());
			texts.put(e.getKey(), RichText.isHtml(src) ? RichText.safe(e.getValue()) : e.getValue());
		}
		// 칸 순서는 원문 순서대로
		Map<String, String> ordered = new LinkedHashMap<>();
		for (String k : fields.keySet()) {
			ordered.put(k, texts.get(k));
		}
		repo.save(q.type(), q.id(), EN, ordered, hashes, r.model());
		return true;
	}

	static String hash(String v) {
		try {
			byte[] d = MessageDigest.getInstance("SHA-256").digest(v.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(d);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

}
