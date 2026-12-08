package com.lftall.ops;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.lightsail.LightsailClient;
import software.amazon.awssdk.services.lightsail.model.InstanceMetricName;
import software.amazon.awssdk.services.lightsail.model.MetricDatapoint;
import software.amazon.awssdk.services.lightsail.model.MetricStatistic;
import software.amazon.awssdk.services.lightsail.model.MetricUnit;
import software.amazon.awssdk.services.lightsail.model.MonthlyTransfer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 바깥 서비스 사용량 가져오기 (#183) — 매시 7분, 서버가 여러 대여도 한 대만. 키가 비면 그 서비스는 건너뜀.
 * - Lightsail: 월 전송량 한도 + 최근 14일 하루 전송량 (Lightsail 은 2주만 보관해서 날짜별로 DB 에 모음)
 * - R2: 버킷별 저장 용량 · 파일 수 + 이번 달 요청 수 (Class A · B). Cloudflare GraphQL 분석 API
 */
@Component
public class UsageFetcher {

	private static final Logger log = LoggerFactory.getLogger(UsageFetcher.class);
	public static final String LIGHTSAIL = "LIGHTSAIL";
	public static final String R2 = "R2";
	private static final String CF_GRAPHQL = "https://api.cloudflare.com/client/v4/graphql";

	/** Lightsail 에서 가져온 값. quotaBytes = 월 전송량 한도 (들어오고 나간 것 합계 기준) */
	public record LightsailData(String instance, Long quotaBytes) {
	}

	public record R2Bucket(String name, long bytes, long objects) {
	}

	/** R2 에서 가져온 값. classA · classB = 이번 달 (UTC) 요청 수 */
	public record R2Data(long storageBytes, long objectCount, long classA, long classB, List<R2Bucket> buckets) {
	}

	private final UsageRepository usage;
	private final JsonMapper json;
	private final String awsAccessKey, awsSecretKey, awsRegion, instance;
	private final String cfAccount, cfToken;
	private final RestClient http;

	public UsageFetcher(UsageRepository usage, JsonMapper json,
			@Value("${lftall.ops.lightsail.access-key:}") String awsAccessKey,
			@Value("${lftall.ops.lightsail.secret-key:}") String awsSecretKey,
			@Value("${lftall.ops.lightsail.region:ap-northeast-2}") String awsRegion,
			@Value("${lftall.ops.lightsail.instance:lftall-api}") String instance,
			@Value("${lftall.ops.cloudflare.account-id:}") String cfAccount,
			@Value("${lftall.ops.cloudflare.api-token:}") String cfToken) {
		this.usage = usage;
		this.json = json;
		this.awsAccessKey = awsAccessKey;
		this.awsSecretKey = awsSecretKey;
		this.awsRegion = awsRegion;
		this.instance = instance;
		this.cfAccount = cfAccount;
		this.cfToken = cfToken;
		var factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(Duration.ofSeconds(5));
		factory.setReadTimeout(Duration.ofSeconds(20));
		this.http = RestClient.builder().requestFactory(factory).build();
	}

	public boolean lightsailConfigured() {
		return !awsAccessKey.isBlank() && !awsSecretKey.isBlank();
	}

	public boolean r2Configured() {
		return !cfAccount.isBlank() && !cfToken.isBlank();
	}

	@Scheduled(cron = "${lftall.jobs.usage-fetch-cron:0 7 * * * *}", zone = "UTC")
	@SchedulerLock(name = "usage-fetch", lockAtMostFor = "PT10M")
	public void fetch() {
		if (lightsailConfigured()) {
			try {
				usage.saveOk(LIGHTSAIL, json.writeValueAsString(lightsail()));
			} catch (RuntimeException e) {
				log.warn("Lightsail 사용량을 가져오지 못했습니다: {}", e.toString());
				usage.saveError(LIGHTSAIL, cut(e.toString()));
			}
		}
		if (r2Configured()) {
			try {
				usage.saveOk(R2, json.writeValueAsString(r2()));
			} catch (RuntimeException e) {
				log.warn("R2 사용량을 가져오지 못했습니다: {}", e.toString());
				usage.saveError(R2, cut(e.toString()));
			}
		}
		// 400일 지난 하루 전송량 삭제
		usage.purgeTransfer(LocalDate.now(ZoneOffset.UTC).minusDays(400));
	}

	LightsailData lightsail() {
		try (LightsailClient c = LightsailClient.builder().region(Region.of(awsRegion))
				.credentialsProvider(
						StaticCredentialsProvider.create(AwsBasicCredentials.create(awsAccessKey, awsSecretKey)))
				.build()) {
			MonthlyTransfer mt = c.getInstance(b -> b.instanceName(instance)).instance().networking()
					.monthlyTransfer();
			Long quota = mt == null || mt.gbPerMonthAllocated() == null ? null
					: mt.gbPerMonthAllocated() * 1_000_000_000L;

			Instant end = Instant.now();
			Instant start = end.truncatedTo(ChronoUnit.DAYS).minus(13, ChronoUnit.DAYS);
			Map<LocalDate, Long> in = daily(c, InstanceMetricName.NETWORK_IN, start, end);
			Map<LocalDate, Long> out = daily(c, InstanceMetricName.NETWORK_OUT, start, end);
			for (LocalDate day : in.keySet()) {
				usage.saveTransfer(day, in.get(day), out.getOrDefault(day, 0L));
			}
			for (LocalDate day : out.keySet()) {
				if (!in.containsKey(day)) {
					usage.saveTransfer(day, 0, out.get(day));
				}
			}
			return new LightsailData(instance, quota);
		}
	}

	private Map<LocalDate, Long> daily(LightsailClient c, InstanceMetricName metric, Instant start, Instant end) {
		var points = c.getInstanceMetricData(b -> b.instanceName(instance).metricName(metric).period(86400)
				.startTime(start).endTime(end).unit(MetricUnit.BYTES).statistics(MetricStatistic.SUM)).metricData();
		Map<LocalDate, Long> out = new java.util.HashMap<>();
		for (MetricDatapoint p : points) {
			if (p.timestamp() != null && p.sum() != null) {
				out.merge(LocalDate.ofInstant(p.timestamp(), ZoneOffset.UTC), p.sum().longValue(), Long::sum);
			}
		}
		return out;
	}

	R2Data r2() {
		Instant now = Instant.now();
		Instant monthStart = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1).atStartOfDay().toInstant(ZoneOffset.UTC);
		String query = """
				query R2($account: string!, $start: Time!, $end: Time!, $dayStart: Time!) {
				  viewer { accounts(filter: { accountTag: $account }) {
				    storage: r2StorageAdaptiveGroups(limit: 100, filter: { datetime_geq: $dayStart, datetime_leq: $end }) {
				      max { objectCount payloadSize metadataSize }
				      dimensions { bucketName }
				    }
				    ops: r2OperationsAdaptiveGroups(limit: 1000, filter: { datetime_geq: $start, datetime_leq: $end }) {
				      sum { requests }
				      dimensions { actionType }
				    }
				  } }
				}""";
		Map<String, Object> body = Map.of("query", query, "variables",
				Map.of("account", cfAccount, "start", monthStart.toString(), "end", now.toString(), "dayStart",
						now.minus(1, ChronoUnit.DAYS).toString()));
		JsonNode res = http.post().uri(CF_GRAPHQL).header("Authorization", "Bearer " + cfToken).body(body)
				.retrieve().body(JsonNode.class);
		if (res == null) {
			throw new IllegalStateException("빈 응답");
		}
		JsonNode errors = res.path("errors");
		if (errors.isArray() && !errors.isEmpty()) {
			throw new IllegalStateException("Cloudflare: " + errors.get(0).path("message").asString(""));
		}
		JsonNode account = res.path("data").path("viewer").path("accounts").path(0);
		if (account.isMissingNode()) {
			throw new IllegalStateException("Cloudflare: 계정을 찾지 못함 (계정 ID · 토큰 권한 확인)");
		}
		List<R2Bucket> buckets = new ArrayList<>();
		long bytes = 0, objects = 0;
		for (JsonNode g : account.path("storage")) {
			long b = g.path("max").path("payloadSize").asLong(0) + g.path("max").path("metadataSize").asLong(0);
			long o = g.path("max").path("objectCount").asLong(0);
			buckets.add(new R2Bucket(g.path("dimensions").path("bucketName").asString(""), b, o));
			bytes += b;
			objects += o;
		}
		long classA = 0, classB = 0;
		for (JsonNode g : account.path("ops")) {
			long n = g.path("sum").path("requests").asLong(0);
			switch (opClass(g.path("dimensions").path("actionType").asString(""))) {
				case 'A' -> classA += n;
				case 'B' -> classB += n;
				default -> {
				}
			}
		}
		return new R2Data(bytes, objects, classA, classB, buckets);
	}

	/** R2 요금 구분: A = 쓰기 · 목록, B = 읽기, F = 무료 (삭제) */
	static char opClass(String action) {
		if (action.startsWith("Delete") || action.equals("AbortMultipartUpload")) {
			return 'F';
		}
		if (action.startsWith("Get") || action.startsWith("Head") || action.equals("UsageSummary")) {
			return 'B';
		}
		return 'A';
	}

	private static String cut(String s) {
		return s.length() > 300 ? s.substring(0, 300) : s;
	}

}
