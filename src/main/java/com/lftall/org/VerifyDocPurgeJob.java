package com.lftall.org;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.lftall.upload.FileStorage;
import com.lftall.upload.UploadRepository;
import com.lftall.upload.UploadRepository.Due;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 구단 인증 서류 삭제 — 매일 04:30 UTC (lftall.jobs.verify-doc-purge-cron), 서버가 여러 대여도 한 대만 (7-14, #76).
 * 개인정보처리방침 "구단 인증 서류: 심사 완료 후 30일".
 * - 대상: VERIFY_DOC 업로드 중 이 파일을 쓴 신청이 모두 심사 끝난 지 30일 지난 것
 *   (재제출에 같은 파일을 다시 쓴 신청이 대기 중이거나 30일 안이면 남김)
 * - 신청에 붙지 않은 서류(저장 실패 등)도 올린 지 30일 지나면 지움
 * - 한 건씩: 업로드 줄 잠금 · 다시 확인 → 저장소 파일 → org_verification_docs · uploads 줄 삭제.
 *   파일 삭제가 실패하면 줄을 남겨 다음 날 다시 시도
 * - 신청(org_verifications) 자체는 남김 — 관리자 처리 기록 · 인증 상태에 필요
 */
@Component
public class VerifyDocPurgeJob {

	private static final Logger log = LoggerFactory.getLogger(VerifyDocPurgeJob.class);

	/** 한 번에 지우는 최대 개수 — 남으면 다음 날 이어서 */
	private static final int BATCH = 500;

	private final UploadRepository uploads;
	private final FileStorage storage;
	private final TransactionTemplate tx;

	public VerifyDocPurgeJob(UploadRepository uploads, FileStorage storage, TransactionTemplate tx) {
		this.uploads = uploads;
		this.storage = storage;
		this.tx = tx;
	}

	@Scheduled(cron = "${lftall.jobs.verify-doc-purge-cron:0 30 4 * * *}", zone = "UTC")
	@SchedulerLock(name = "verify-doc-purge", lockAtMostFor = "PT30M")
	public void run() {
		int purged = purgeDue();
		if (purged > 0) {
			log.info("보관 기간이 지난 구단 인증 서류 {}개를 지웠습니다", purged);
		}
	}

	/** 지운 서류 수 (테스트에서 직접 부름) */
	public int purgeDue() {
		List<UUID> due = uploads.dueIds(Due.VERIFY_DOC, BATCH);
		int purged = 0;
		for (UUID id : due) {
			try {
				purged += tx.execute(status -> purgeOne(id));
			} catch (RuntimeException e) {
				log.warn("인증 서류 삭제 실패 — 다음 날 다시 시도: upload {}", id, e);
			}
		}
		return purged;
	}

	/** 한 건 — 업로드 줄을 잠그고 다시 확인 (그 사이 재제출에 다시 쓰였으면 남김) → 파일 → 줄 삭제 */
	private int purgeOne(UUID id) {
		Optional<String> key = uploads.lockIfDue(Due.VERIFY_DOC, id);
		if (key.isEmpty()) {
			return 0;
		}
		storage.delete(true, key.get()); // 실패하면 예외 → 줄 삭제도 롤백
		uploads.deleteVerifyDocLinks(id);
		return uploads.delete(id);
	}

}
