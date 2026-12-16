package com.lftall.ops;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import com.lftall.ops.DbStatsRepository.Connections;
import com.lftall.ops.DbStatsRepository.LongQuery;
import com.lftall.ops.DbStatsRepository.Table;
import com.lftall.ops.SystemProbe.Disk;
import com.lftall.ops.SystemProbe.Job;
import com.lftall.ops.SystemProbe.Jvm;
import com.lftall.ops.SystemProbe.Pool;
import com.lftall.ops.TrafficRepository.Hour;
import com.lftall.ops.UsageFetcher.R2Bucket;
import com.lftall.translate.TranslationService.Overview;

/** GET /api/admin/server-status 응답 (#183). 크기는 모두 바이트, 비율은 0~1, 시각은 UTC */
public final class ServerStatusDtos {

	private ServerStatusDtos() {
	}

	/**
	 * warnings = 기준을 넘은 항목 코드 (DISK_HIGH · HEAP_HIGH · DB_CONNECTIONS_HIGH · POOL_WAITING · LONG_QUERY ·
	 * JOB_FAILED · ERROR_RATE_HIGH · LIGHTSAIL_TRANSFER_HIGH · R2_STORAGE_HIGH · R2_CLASS_A_HIGH · R2_CLASS_B_HIGH ·
	 * USAGE_FETCH_FAILED · TRANSLATE_CAPPED). 화면은 이 코드로 빨간 표시만 (알림은 안 보냄).
	 * translate = AI 번역 (#203): 켜짐 · 이번 달 비용과 상한 · 대기열 · 종류별 번역 수 · 마지막 번역 시각
	 */
	public record ServerStatus(Instant at, List<String> warnings, Server server, Db db, Traffic traffic,
			List<Job> jobs, LightsailUsage lightsail, R2Usage r2, Overview translate) {
	}

	public record Server(Jvm jvm, Disk disk) {
	}

	/** pool = 앱 연결 풀 (모르면 null). cacheHitRatio = 아직 읽은 게 없으면 null */
	public record Db(long sizeBytes, List<Table> tables, Connections connections, Pool pool,
			List<LongQuery> longQueries, Double cacheHitRatio) {
	}

	/** API 하나의 기간 합계. route = 주소 모양 (예: /api/postings/{id}) */
	public record RouteStat(String method, String route, long requests, long serverErrors, long avgMs, long maxMs) {
	}

	/**
	 * hours = 시간별 점 (빈 시간은 0, 지금 시간까지). total = 기간 합계, last24h = 최근 24시간 합계.
	 * slowRoutes = 평균 응답이 느린 API 5개 (5번 넘게 불린 것만), busyRoutes = 많이 불린 API 5개
	 */
	public record Traffic(int days, List<Hour> hours, Hour total, Hour last24h, List<RouteStat> slowRoutes,
			List<RouteStat> busyRoutes) {
	}

	/**
	 * status: NOT_CONFIGURED (키 없음) · PENDING (키는 있는데 아직 못 가져옴) · OK · ERROR (마지막 시도 실패, 값은 그 전 것).
	 * monthIn · monthOut = 이번 달 (UTC) 합계, since = 이번 달 기록이 있는 첫 날 (기능 시작 전 날은 빠짐)
	 */
	public record LightsailUsage(String status, Instant fetchedAt, String error, Instant failedAt, String instance,
			Long quotaBytes, long monthInBytes, long monthOutBytes, LocalDate since) {
	}

	/** 무료 한도: 저장 10GB · Class A 100만 · Class B 1,000만 (한 달) */
	public record R2Usage(String status, Instant fetchedAt, String error, Instant failedAt, Long storageBytes,
			Long objectCount, Long classA, Long classB, List<R2Bucket> buckets, long freeStorageBytes,
			long freeClassA, long freeClassB) {
	}

}
