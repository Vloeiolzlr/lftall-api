package com.lftall.board;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 대전 게시판 예약 작업 — 기본 5분마다 (lftall.jobs.board-interval)
 * - 경기 시각이 지난 열린 글 → CLOSED (자동 내림), 그 글의 대기 신청도 CLOSED
 * - 48시간 또는 경기 시각까지 답이 없는 게시판 신청 → CLOSED
 * 목록은 읽을 때도 경기 시각으로 거르므로, 이 작업은 DB 값을 맞춰 두는 정리용 (신청함 · 알림 단계가 DB 값을 봄)
 */
@Component
public class BoardJob {

	private static final Logger log = LoggerFactory.getLogger(BoardJob.class);

	private final BoardRepository board;

	public BoardJob(BoardRepository board) {
		this.board = board;
	}

	@Scheduled(initialDelayString = "PT1M", fixedDelayString = "${lftall.jobs.board-interval:PT5M}")
	@SchedulerLock(name = "board", lockAtMostFor = "PT4M")
	public void run() {
		int closed = board.closePast();
		if (closed > 0) {
			log.info("경기 시각이 지난 대전 게시판 글 {}건을 내렸습니다", closed);
		}
		int expired = board.closeExpiredRequests();
		if (expired > 0) {
			log.info("답이 없던 대전 게시판 신청 {}건을 마감했습니다", expired);
		}
	}

}
