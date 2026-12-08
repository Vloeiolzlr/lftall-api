package com.lftall.indexnow;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.lftall.indexnow.IndexNowClient.Outcome;
import com.lftall.indexnow.IndexNowClient.Result;
import com.lftall.indexnow.IndexNowRepository.Changed;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 10분마다 새로 생기거나 바뀐 공개 글 주소를 IndexNow 로 보냄 (#185). 서버가 2대여도 ShedLock 으로 한쪽만.
 * - 한국어 주소와 영어(/en) 주소를 같이 보냄 → 글 하나에 주소 2개, 한 번에 글 5000개(주소 1만 개)까지
 * - 방금(1분 안) 바뀐 글은 다음 차례로 미룸 — 아직 커밋 안 된 저장을 건너뛰지 않게
 * - 잠깐 실패(429 · 5xx · 연결)면 기록만 하고 다음 차례에 같은 글부터 다시
 * - 거절(400 · 403 · 422 = 키 · 주소 문제)이면 예외 → #api-에러 알림 (SchedulingConfig), 고칠 때까지 계속 알림
 * - 키가 비면(로컬 · 테스트) 아무것도 안 함. 나중에 키를 넣으면 그때까지 쌓인 것부터 보냄
 */
@Component
public class IndexNowJob {

	static final int MAX_ROWS = IndexNowClient.MAX_URLS / 2;
	static final Duration SETTLE = Duration.ofMinutes(1);

	private final IndexNowClient client;
	private final IndexNowRepository repo;

	public IndexNowJob(IndexNowClient client, IndexNowRepository repo) {
		this.client = client;
		this.repo = repo;
	}

	@Scheduled(initialDelayString = "PT2M", fixedDelayString = "${lftall.jobs.indexnow-interval:PT10M}")
	@SchedulerLock(name = "indexnow", lockAtMostFor = "PT5M")
	public void run() {
		send();
	}

	/** 한 차례 — 보낸 주소 수 (테스트에서도 부름) */
	public int send() {
		if (!client.enabled()) {
			return 0;
		}
		Instant now = repo.dbNow();
		Instant until = now.minus(SETTLE);
		Instant after = repo.state().sentUntil();
		if (!until.isAfter(after)) {
			return 0;
		}
		List<Changed> rows = repo.changed(after, until, MAX_ROWS);
		// 꽉 찼으면 이번엔 마지막 글 시각까지만 (같은 시각 글이 잘리지 않게 그 시각은 다음 차례에 다시)
		Instant sentUntil = until;
		if (rows.size() == MAX_ROWS) {
			Instant last = rows.get(rows.size() - 1).updatedAt();
			List<Changed> head = rows.stream().filter(r -> r.updatedAt().isBefore(last)).toList();
			if (!head.isEmpty()) {
				rows = head;
				sentUntil = head.get(head.size() - 1).updatedAt();
			} else {
				sentUntil = last; // 5000개가 전부 같은 시각 — 그냥 보냄
			}
		}
		List<String> urls = urls(rows);
		Outcome out = client.submit(urls);
		if (out.result() == Result.SENT) {
			repo.sent(sentUntil, urls.size(), now);
			return urls.size();
		}
		if (out.result() == Result.OFF) {
			return 0;
		}
		repo.failed(out.error(), now);
		if (out.result() == Result.REJECTED) {
			throw new IllegalStateException("IndexNow 가 주소를 거절했어요 (키 파일 · INDEXNOW_KEY 확인): " + out.error());
		}
		return 0;
	}

	/** 글마다 한국어 · 영어 주소 */
	List<String> urls(List<Changed> rows) {
		String base = client.webUrl();
		var out = new ArrayList<String>(rows.size() * 2);
		for (Changed r : rows) {
			out.add(base + r.path());
			out.add(base + "/en" + r.path());
		}
		return out;
	}
}
