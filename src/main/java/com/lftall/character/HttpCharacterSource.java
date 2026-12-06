package com.lftall.character;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.lftall.common.Codes.Game;

import tools.jackson.databind.JsonNode;

/**
 * 공개 데이터에서 캐릭터 목록 받기 (#163).
 * - LoL: Riot 공식 Data Dragon (최신 버전의 ko_KR · en_US champion.json), slug = 챔피언 id 소문자 ("monkeyking")
 * - 발로란트: valorant-api.com (공개 커뮤니티 API, 플레이 가능한 요원만), slug = 영어 이름 ("kay-o")
 * - 오버워치: 블리자드 공식 영웅 페이지 ko-kr · en-us 의 /heroes/{slug} 링크 (HTML 을 jsoup 으로 읽음)
 * 너무 적게 나오면 (페이지 구조가 바뀜) 예외 → 기존 목록은 그대로
 */
@Component
public class HttpCharacterSource implements CharacterSource {

	static final String DDRAGON = "https://ddragon.leagueoflegends.com";
	static final String VALORANT = "https://valorant-api.com/v1/agents?isPlayableCharacter=true&language=";
	static final String OVERWATCH = "https://overwatch.blizzard.com/%s/heroes/";

	/** 이보다 적으면 잘못 읽은 것으로 봄 (2026-12 기준 LoL 170+ · 발로란트 28 · 오버워치 54) */
	static final Map<Game, Integer> MIN = Map.of(Game.LOL, 100, Game.VAL, 15, Game.OW2, 30);

	private static final Pattern HERO_LINK = Pattern.compile("/heroes/([a-z0-9]+(?:-[a-z0-9]+)*)/?(?:[?#].*)?$");

	/** 영웅 카드에 붙는 배지 글자 (이름 뒤에 붙어 읽히면 뗌) */
	private static final Pattern BADGE = Pattern.compile("\\s*(신규|NEW|New|new)\\s*$");

	private final RestClient http;

	public HttpCharacterSource() {
		var factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(Duration.ofSeconds(10));
		factory.setReadTimeout(Duration.ofSeconds(30));
		this.http = RestClient.builder().requestFactory(factory)
				.defaultHeader(HttpHeaders.USER_AGENT, "Mozilla/5.0 (compatible; LFTALL/1.0; +https://lftall.com)")
				.build();
	}

	@Override
	public List<Fetched> fetch(Game game) {
		List<Fetched> out = switch (game) {
			case LOL -> lol();
			case VAL -> valorant();
			case OW2 -> overwatch();
		};
		if (out.size() < MIN.get(game)) {
			throw new IllegalStateException(game + " 캐릭터를 " + out.size() + "개만 읽었습니다 (출처 모양이 바뀐 듯)");
		}
		return out;
	}

	// ─────────── LoL ───────────

	private List<Fetched> lol() {
		JsonNode versions = get(DDRAGON + "/api/versions.json");
		String v = versions.get(0).asString();
		JsonNode ko = get(DDRAGON + "/cdn/" + v + "/data/ko_KR/champion.json").get("data");
		JsonNode en = get(DDRAGON + "/cdn/" + v + "/data/en_US/champion.json").get("data");
		List<Fetched> out = new ArrayList<>();
		for (var e : ko.properties()) {
			JsonNode enChamp = en.get(e.getKey());
			if (enChamp == null) {
				continue;
			}
			add(out, e.getKey().toLowerCase(Locale.ROOT), e.getValue().get("name").asString(),
					enChamp.get("name").asString());
		}
		return out;
	}

	// ─────────── 발로란트 ───────────

	private List<Fetched> valorant() {
		Map<String, String> koByUuid = new LinkedHashMap<>();
		for (JsonNode a : get(VALORANT + "ko-KR").get("data")) {
			koByUuid.put(a.get("uuid").asString(), a.get("displayName").asString());
		}
		List<Fetched> out = new ArrayList<>();
		for (JsonNode a : get(VALORANT + "en-US").get("data")) {
			String ko = koByUuid.get(a.get("uuid").asString());
			String en = a.get("displayName").asString();
			if (ko != null) {
				add(out, slugOf(en), ko, en);
			}
		}
		return out;
	}

	// ─────────── 오버워치 ───────────

	private List<Fetched> overwatch() {
		Map<String, String> ko = heroes(Jsoup.parse(text(OVERWATCH.formatted("ko-kr")), OVERWATCH.formatted("ko-kr")));
		Map<String, String> en = heroes(Jsoup.parse(text(OVERWATCH.formatted("en-us")), OVERWATCH.formatted("en-us")));
		List<Fetched> out = new ArrayList<>();
		ko.forEach((slug, name) -> add(out, slug, name, en.getOrDefault(slug, name)));
		return out;
	}

	/** 영웅 페이지 HTML → slug: 이름. /heroes/{slug} 로 가는 링크마다 하나 (같은 slug 는 처음 것) */
	static Map<String, String> heroes(Document doc) {
		Map<String, String> out = new LinkedHashMap<>();
		for (Element a : doc.select("a[href*=/heroes/]")) {
			String href = a.absUrl("href").isEmpty() ? a.attr("href") : a.absUrl("href");
			Matcher m = HERO_LINK.matcher(href);
			if (!m.find() || out.containsKey(m.group(1))) {
				continue;
			}
			String name = heroName(a);
			if (!name.isEmpty()) {
				out.put(m.group(1), name);
			}
		}
		return out;
	}

	/** 카드 안 이름 칸이 있으면 그 글자, 없으면 링크 글자에서 배지를 뗀 것 */
	private static String heroName(Element a) {
		Element copy = a.clone();
		copy.select("[slot=badge], [class*=badge], blz-badge, img, svg").remove();
		for (String q : new String[] { "[slot=heading]", "[class*=name]", "h1, h2, h3, h4" }) {
			Element e = copy.selectFirst(q);
			if (e != null && !e.text().isBlank()) {
				return clean(e.text());
			}
		}
		return clean(copy.text());
	}

	private static String clean(String s) {
		return BADGE.matcher(s.replace(' ', ' ').trim()).replaceAll("").trim();
	}

	// ─────────── 공통 ───────────

	/** "KAY/O" → "kay-o", "Soldier: 76" → "soldier-76" */
	static String slugOf(String name) {
		return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
	}

	private static void add(List<Fetched> out, String slug, String ko, String en) {
		String k = ko == null ? "" : ko.trim();
		String e = en == null ? "" : en.trim();
		boolean ok = slug.matches("[a-z0-9]+(-[a-z0-9]+)*") && slug.length() <= 40
				&& !k.isEmpty() && k.length() <= 30 && !e.isEmpty() && e.length() <= 30
				&& out.stream().noneMatch(f -> f.slug().equals(slug));
		if (ok) {
			out.add(new Fetched(slug, k, e));
		}
	}

	private JsonNode get(String url) {
		JsonNode body = http.get().uri(URI.create(url)).retrieve().body(JsonNode.class);
		if (body == null) {
			throw new IllegalStateException("빈 응답: " + url);
		}
		return body;
	}

	private String text(String url) {
		String body = http.get().uri(URI.create(url)).header(HttpHeaders.ACCEPT_LANGUAGE, url.contains("ko-kr") ? "ko-KR" : "en-US")
				.retrieve().body(String.class);
		if (body == null) {
			throw new IllegalStateException("빈 응답: " + url);
		}
		return body;
	}

}
