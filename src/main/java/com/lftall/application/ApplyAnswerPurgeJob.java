package com.lftall.application;

import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.lftall.upload.FileStorage;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 지원서 답 · 파일 삭제 — 매일 04:50 UTC (lftall.jobs.apply-answer-purge-cron), 서버가 여러 대여도 한 대만 (#102).
 * 개인정보처리방침 "지원서 답변: 공고 마감 후 90일".
 * 1) 답: 공고가 마감된 지 90일 지났거나 취소한 지원의 answers 를 비우고 answers_purged_at 을 찍음
 *    (지원 줄 · 상태 · 프로필 스냅샷은 남김 — 지원 내역 · 집계에 필요)
 * 2) 파일: 지원서 파일(APPLY_FILE) 중 올린 지 하루 지났고 어느 지원의 FILE 답에도 없는 것
 *    (지원하기 전 올려 둔 파일은 하루 동안 남김. 공고를 지우거나 답을 비우면 여기서 지워짐)
 *    한 건씩: 업로드 줄 잠금 · 다시 확인 → 저장소 파일 → uploads 줄 삭제. 파일 삭제가 실패하면 다음 날 다시 시도
 */
@Component
public class ApplyAnswerPurgeJob {

	private static final Logger log = LoggerFactory.getLogger(ApplyAnswerPurgeJob.class);

	/** 한 번에 지우는 최대 파일 수 — 남으면 다음 날 이어서 */
	private static final int BATCH = 500;

	/** 지울 때가 된 지원서 파일 (uploads u) */
	private static final String DUE_FILE = """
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
	private final FileStorage storage;
	private final TransactionTemplate tx;

	public ApplyAnswerPurgeJob(JdbcTemplate jdbc, FileStorage storage, TransactionTemplate tx) {
		this.jdbc = jdbc;
		this.storage = storage;
		this.tx = tx;
	}

	@Scheduled(cron = "${lftall.jobs.apply-answer-purge-cron:0 50 4 * * *}", zone = "UTC")
	@SchedulerLock(name = "apply-answer-purge", lockAtMostFor = "PT30M")
	public void run() {
		int answers = purgeAnswers();
		int files = purgeFiles();
		if (answers + files > 0) {
			log.info("보관 기간이 지난 지원서 답 {}건 · 파일 {}개를 지웠습니다", answers, files);
		}
	}

	/** 답을 지운 지원 수 (테스트에서 직접 부름) */
	public int purgeAnswers() {
		return jdbc.update("""
				UPDATE applications a
				   SET answers = NULL, answers_purged_at = now()
				  FROM postings p
				 WHERE p.id = a.posting_id
				   AND a.answers IS NOT NULL
				   AND (a.canceled_at IS NOT NULL
				        OR (p.status = 'CLOSED' AND coalesce(p.closed_at, p.updated_at) < now() - interval '90 days')
				        OR p.closes_at < now() - interval '90 days')""");
	}

	/** 지운 파일 수 (테스트에서 직접 부름) */
	public int purgeFiles() {
		List<UUID> due = jdbc.queryForList(
				"SELECT u.id FROM uploads u WHERE " + DUE_FILE + " ORDER BY u.created_at LIMIT ?", UUID.class, BATCH);
		int purged = 0;
		for (UUID id : due) {
			try {
				purged += tx.execute(status -> purgeOne(id));
			}
			catch (RuntimeException e) {
				log.warn("지원서 파일 삭제 실패 — 다음 날 다시 시도: upload {}", id, e);
			}
		}
		return purged;
	}

	/** 한 건 — 업로드 줄을 잠그고 다시 확인 (그 사이 지원에 쓰였으면 남김) → 파일 → 줄 삭제 */
	private int purgeOne(UUID id) {
		List<String> key = jdbc.queryForList(
				"SELECT u.storage_key FROM uploads u WHERE u.id = ? AND " + DUE_FILE + " FOR UPDATE OF u", String.class,
				id);
		if (key.isEmpty()) {
			return 0;
		}
		storage.delete(true, key.getFirst()); // 실패하면 예외 → 줄 삭제도 롤백
		return jdbc.update("DELETE FROM uploads WHERE id = ?", id);
	}

}
