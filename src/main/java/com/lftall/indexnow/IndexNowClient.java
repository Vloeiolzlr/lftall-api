package com.lftall.indexnow;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * IndexNow 로 주소 보내기 (#185). https://www.indexnow.org/documentation
 * api.indexnow.org 에 보내면 네이버 · Bing · Yandex 등 참여한 검색엔진이 같이 받아요.
 * 키 파일은 웹(lftall-web #172)이 https://lftall.com/{키}.txt 로 내놓고 있어요. 키가 비면 아무것도 안 보냄.
 */
@Component
public class IndexNowClient {

	private static final Logger log = LoggerFactory.getLogger(IndexNowClient.class);

	/** 한 번에 보낼 수 있는 주소 수 (IndexNow 규칙) */
	public static final int MAX_URLS = 10_000;

	/** 보낸 결과. RETRY = 잠깐 안 됨(다음 차례에 다시), REJECTED = 키 · 주소 문제(사람이 봐야 함) */
	public enum Result {
		OFF, SENT, RETRY, REJECTED
	}

	private final String key;
	private final String endpoint;
	private final String webUrl;
	private final String host;
	private final RestClient http;

	public IndexNowClient(@Value("${lftall.indexnow.key:}") String key,
			@Value("${lftall.indexnow.endpoint:https://api.indexnow.org/indexnow}") String endpoint,
			@Value("${lftall.web-url:http://localhost:3000}") String webUrl) {
		this.key = key == null ? "" : key.trim();
		this.endpoint = endpoint;
		this.webUrl = webUrl.endsWith("/") ? webUrl.substring(0, webUrl.length() - 1) : webUrl;
		this.host = URI.create(this.webUrl).getHost();
		var factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(Duration.ofSeconds(5));
		factory.setReadTimeout(Duration.ofSeconds(20));
		this.http = RestClient.builder().requestFactory(factory).build();
	}

	public boolean enabled() {
		return !key.isEmpty();
	}

	/** 사이트 주소 (예: https://lftall.com) — 보낼 주소를 만들 때 씀 */
	public String webUrl() {
		return webUrl;
	}

	/** 결과와 실패 이유 (성공하면 null) */
	public record Outcome(Result result, String error) {
	}

	/** urls 는 모두 webUrl 아래 주소여야 함 (다른 도메인이면 422). 비어 있으면 보내지 않고 SENT */
	public Outcome submit(List<String> urls) {
		if (!enabled()) {
			return new Outcome(Result.OFF, null);
		}
		if (urls.isEmpty()) {
			return new Outcome(Result.SENT, null);
		}
		if (urls.size() > MAX_URLS) {
			throw new IllegalArgumentException("한 번에 " + MAX_URLS + "개까지: " + urls.size());
		}
		Map<String, Object> body = Map.of("host", host, "key", key, "keyLocation", webUrl + "/" + key + ".txt",
				"urlList", urls);
		try {
			var res = http.post().uri(endpoint).contentType(MediaType.APPLICATION_JSON).body(body).retrieve()
					.toBodilessEntity();
			log.info("IndexNow {}건 보냄 ({})", urls.size(), res.getStatusCode().value());
			return new Outcome(Result.SENT, null);
		} catch (RestClientResponseException e) {
			int status = e.getStatusCode().value();
			String why = status + " " + e.getResponseBodyAsString();
			// 403 = 키 파일이 안 맞음, 422 = 다른 도메인 주소 · 키 형식, 400 = 형식 → 다시 보내도 같음
			if (status == 400 || status == 403 || status == 422) {
				log.warn("IndexNow 거절 {}", why);
				return new Outcome(Result.REJECTED, why);
			}
			log.warn("IndexNow 잠깐 실패 {} — 다음 차례에 다시", why);
			return new Outcome(Result.RETRY, why);
		} catch (RuntimeException e) {
			log.warn("IndexNow 연결 실패 {} — 다음 차례에 다시", e.toString());
			return new Outcome(Result.RETRY, e.toString());
		}
	}
}
