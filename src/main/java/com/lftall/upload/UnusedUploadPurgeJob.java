package com.lftall.upload;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.lftall.upload.UploadRepository.Due;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 안 쓰는 공개 파일 삭제 — 매일 05:00 UTC (lftall.jobs.unused-upload-purge-cron), 서버가 여러 대여도 한 대만 (8-6, #90).
 * 프로필 사진 · 로고 · 공고 이미지 등을 바꾸거나 내리면 옛 파일이 저장소에 남으므로 정리.
 * 1) 기록은 있는데 안 쓰는 파일:
 * - 대상: 공개 업로드 중 올린 지 하루가 지났고, 아래 어느 칸에도 주소(storage_key)가 없는 것
 *   (올리고 저장하기 전 · 임시저장 중인 파일은 하루 동안 남김)
 * - 비공개(인증 서류)는 VerifyDocPurgeJob 이 따로 지움
 * - 한 건씩: 업로드 줄 잠금 · 다시 확인 → 저장소 파일 → uploads 줄 삭제. 파일 삭제가 실패하면 줄을 남겨 다음 날 다시 시도
 * 2) 기록 없는 파일: 파일 저장 직후 서버가 꺼지는 등으로 uploads 줄이 안 생긴 파일. 두 버킷을 훑어서
 *    하루 지났는데 uploads 에 없는 파일을 지움 (비공개 버킷 포함)
 * 쓰는 칸 목록(USED_IN) · SQL 은 UploadRepository. 새 표 · 칸에 업로드 주소를 저장하게 되면 거기 USED_IN 에 꼭 추가
 */
@Component
public class UnusedUploadPurgeJob {

	private static final Logger log = LoggerFactory.getLogger(UnusedUploadPurgeJob.class);

	/** 한 번에 지우는 최대 개수 — 남으면 다음 날 이어서 */
	private static final int BATCH = 500;

	private final UploadRepository uploads;
	private final FileStorage storage;
	private final TransactionTemplate tx;

	public UnusedUploadPurgeJob(UploadRepository uploads, FileStorage storage, TransactionTemplate tx) {
		this.uploads = uploads;
		this.storage = storage;
		this.tx = tx;
	}

	@Scheduled(cron = "${lftall.jobs.unused-upload-purge-cron:0 0 5 * * *}", zone = "UTC")
	@SchedulerLock(name = "unused-upload-purge", lockAtMostFor = "PT30M")
	public void run() {
		int purged = purgeDue();
		int strays = purgeStrays();
		if (purged + strays > 0) {
			log.info("안 쓰는 공개 파일 {}개 · 기록 없는 파일 {}개를 지웠습니다", purged, strays);
		}
	}

	/** 지운 파일 수 (테스트에서 직접 부름) */
	public int purgeDue() {
		List<UUID> due = uploads.dueIds(Due.UNUSED, BATCH);
		int purged = 0;
		for (UUID id : due) {
			try {
				purged += tx.execute(status -> purgeOne(id));
			}
			catch (RuntimeException e) {
				log.warn("안 쓰는 파일 삭제 실패 — 다음 날 다시 시도: upload {}", id, e);
			}
		}
		return purged;
	}

	/** 기록 없는 파일 — 하루 지난 것, 지운 수 */
	public int purgeStrays() {
		return purgeStrays(Instant.now().minus(Duration.ofDays(1)), "");
	}

	/** before 보다 먼저 올라간, prefix 로 시작하는 기록 없는 파일 — 지운 수 (테스트는 자기 prefix 만) */
	public int purgeStrays(Instant before, String prefix) {
		return purgeStrays(before, prefix, BATCH);
	}

	/**
	 * 버킷별로 기록 없는 파일을 limit 개 찾을 때까지 (또는 끝까지) 훑어서 지움.
	 * 기록 확인 뒤에 개수를 자름 — 앞에서 자르면 기록 있는 파일로 꽉 차서 뒤쪽은 영영 못 봄 (#120)
	 */
	public int purgeStrays(Instant before, String prefix, int limit) {
		int purged = 0;
		for (boolean isPrivate : new boolean[] { false, true }) {
			List<String> strays;
			try (var keys = storage.keysOlderThan(isPrivate, prefix, before)) {
				strays = keys.filter(key -> !uploads.existsByKey(key))
						.limit(limit)
						.toList();
			}
			for (String key : strays) {
				try {
					storage.delete(isPrivate, key);
					purged++;
				}
				catch (RuntimeException e) {
					log.warn("기록 없는 파일 삭제 실패 — 다음 날 다시 시도: {}", key, e);
				}
			}
		}
		return purged;
	}

	/** 한 건 — 업로드 줄을 잠그고 다시 확인 (그 사이 다시 쓰였으면 남김) → 파일 → 줄 삭제 */
	private int purgeOne(UUID id) {
		Optional<String> key = uploads.lockIfDue(Due.UNUSED, id);
		if (key.isEmpty()) {
			return 0;
		}
		storage.delete(false, key.get()); // 실패하면 예외 → 줄 삭제도 롤백
		return uploads.delete(id);
	}

}
