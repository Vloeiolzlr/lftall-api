package com.lftall.org;

import static com.lftall.common.Forms.choice;
import static com.lftall.common.Forms.max;
import static com.lftall.common.Forms.need;
import static com.lftall.common.Forms.strip;
import static com.lftall.common.error.ApiException.invalid;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.lftall.common.Codes.Game;
import com.lftall.common.Codes.Level;
import com.lftall.common.Codes.Region;
import com.lftall.common.ReviewStatus;
import com.lftall.common.error.ApiException;
import com.lftall.common.text.RichText;
import com.lftall.org.OrgDtos.FormLink;
import com.lftall.org.OrgDtos.OrgForm;
import com.lftall.org.OrgDtos.OrgLink;
import com.lftall.org.OrgRepository.LastVerification;
import com.lftall.org.OrgRepository.OrgData;
import com.lftall.translate.TranslationRepository.Target;
import com.lftall.translate.TranslationService;
import com.lftall.upload.FileStorage;

import tools.jackson.databind.json.JsonMapper;

/**
 * 구단 정보 저장 규칙 (#225) — 내 구단 · 관리자 수정 · 대신 만든 구단이 같이 씀.
 * 칸 검사 · 게임 · 채널 · 로고 확인 · 인증 신청 (BUSINESS · LEAGUE + 내가 VERIFY_DOC 로 올린 서류) · 번역 대기열
 */
@Component
class OrgWriter {

	private static final int MAX_LINKS = 10;
	private static final List<String> LEAGUES = List.of("TIER1", "TIER2", "AMATEUR");
	private static final Map<String, String> DOC_TYPES = Map.of("BUSINESS", "사업자등록증", "LEAGUE", "리그 참가 확인 자료");
	private static final Map<String, String> REF_KEYS = Map.of("BUSINESS", "사업자등록번호", "LEAGUE", "리그 · 시즌");

	private final OrgRepository orgs;
	private final FileStorage storage;
	private final JsonMapper json;
	private final String verifyDocPrefix;
	private final TranslationService translations;

	OrgWriter(OrgRepository orgs, FileStorage storage, JsonMapper json, @Value("${lftall.api-url}") String apiUrl,
			TranslationService translations) {
		this.orgs = orgs;
		this.storage = storage;
		this.json = json;
		this.verifyDocPrefix = apiUrl.replaceAll("/+$", "") + "/api/admin/uploads/";
		this.translations = translations;
	}

	/** byAdmin = 관리자 수정 (인증 신청 안 함, 로고는 지우기만 — 대신 만든 구단은 관리자가 올린 로고도 됨) */
	String save(OrgData o, UUID userId, OrgForm f, boolean byAdmin) {
		if (f == null) {
			throw invalid("구단 정보를 보내 주세요");
		}
		o.name = need(f.name(), 50, "구단명(name)");
		o.games = games(f, o.games);
		o.league = choice(f.league(), "소속 리그(league)");
		if (!LEAGUES.contains(o.league)) {
			throw invalid("소속 리그(league)는 TIER1 · TIER2 · AMATEUR 중 하나입니다");
		}
		o.level = ("AMATEUR".equals(o.league) ? Level.AMATEUR : Level.PRO).name(); // 보낸 level 은 무시
		o.region = Region.parse(choice(f.region(), "활동 지역(region)"))
				.orElseThrow(() -> invalid("활동 지역(region)을 확인해 주세요")).name();
		o.founded = max(f.founded(), 20, "founded");
		o.intro = RichText.clean(f.intro(), 2000, "intro"); // 편집기 HTML 정리 · 보이는 글자 수 (#136)
		// 대신 만든 구단은 연락처를 두지 않음 (공개 links 만, #110)
		o.discord = o.managed ? null : max(f.discord(), 100, "discord");
		o.email = o.managed ? null : max(f.email(), 254, "email");
		if (o.discord == null && o.email == null && !o.managed) {
			throw invalid("디스코드나 이메일 중 하나는 반드시 남겨주세요");
		}
		if (o.email != null && !o.email.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
			throw invalid("이메일 형식이 아닙니다");
		}
		o.linksJson = json.writeValueAsString(links(f.links()));
		if (byAdmin && !o.managed && f.logoUrl() != null && !f.logoUrl().isBlank() && !f.logoUrl().strip().equals(o.logoUrl)) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "ADMIN_IMAGE_DELETE_ONLY", "관리자는 로고를 지우기만 할 수 있습니다");
		}
		o.logoUrl = logo(f.logoUrl(), o.logoUrl, userId);
		orgs.update(o);

		if (!byAdmin) {
			requestVerification(o, userId, f);
		}
		translations.enqueue(Target.ORG, o.id); // 번역 켠 공고가 있을 때만 소개를 영어로 (#199)
		return o.id.toString();
	}

	/** verify 가 BUSINESS · LEAGUE 면 인증 신청 1건 (LATER · 비어 있으면 아무것도 안 함) */
	private void requestVerification(OrgData o, UUID userId, OrgForm f) {
		String route = strip(f.verify());
		if (route == null || "LATER".equals(route)) {
			return;
		}
		if (!DOC_TYPES.containsKey(route)) {
			throw invalid("인증 방법(verify)은 BUSINESS · LEAGUE · LATER 중 하나입니다");
		}
		// 상태로 막히는 건 서류 확인보다 먼저 (화면은 인증 칸을 막아 두지만, 예전 화면이 보내도 409 로)
		if (o.verified) {
			throw new ApiException(HttpStatus.CONFLICT, "ALREADY_VERIFIED", "이미 인증된 구단입니다. 바꿀 내용이 있으면 운영팀에 문의해 주세요");
		}
		LastVerification last = orgs.lastVerification(o.id).orElse(null);
		if (last != null && last.status() == ReviewStatus.PENDING) {
			throw pending();
		}
		boolean rejected = last != null && last.status() == ReviewStatus.REJECTED;
		if (rejected && !Boolean.TRUE.equals(last.allowResubmit())) {
			throw new ApiException(HttpStatus.CONFLICT, "RESUBMIT_NOT_ALLOWED", "다시 제출할 수 없는 신청입니다. 운영팀에 문의해 주세요");
		}
		UUID uploadId = verifyDoc(f.verifyFileUrl(), userId);

		String ref = max(f.verifyRef(), 60, "verifyRef");
		var facts = ref == null ? List.of() : List.of(Map.of("k", REF_KEYS.get(route), "v", ref));
		try {
			orgs.insertVerification(o.id, route, orgs.userEmail(userId), json.writeValueAsString(facts),
					rejected, uploadId, DOC_TYPES.get(route));
		}
		catch (DuplicateKeyException e) { // 동시에 두 번 신청
			throw pending();
		}
	}

	/** 인증 서류 url = {api}/api/admin/uploads/{id} 이고, 내가 VERIFY_DOC 로 올린 파일이어야 함 */
	private UUID verifyDoc(String url, UUID userId) {
		String u = strip(url);
		if (u == null) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "VERIFY_DOC_REQUIRED", "인증 서류를 올려 주세요");
		}
		UUID id = null;
		if (u.startsWith(verifyDocPrefix)) {
			try {
				id = UUID.fromString(u.substring(verifyDocPrefix.length()));
			}
			catch (IllegalArgumentException e) {
				// 아래에서 INVALID_UPLOAD
			}
		}
		if (id == null || !orgs.ownsPrivateUpload(userId, "VERIFY_DOC", id)) {
			throw invalidUpload("직접 올린 인증 서류만 낼 수 있습니다");
		}
		return id;
	}

	/** 로고: null(안 보냄)이면 그대로, "" 이면 지움, 바뀌었으면 내가 ORG_LOGO 로 올린 공개 파일인지 확인 */
	private String logo(String url, String current, UUID userId) {
		if (url == null) {
			return current;
		}
		String u = max(url, 500, "logoUrl");
		if (u == null || u.equals(current)) {
			return u;
		}
		String prefix = storage.publicUrl("");
		if (!u.startsWith(prefix) || !orgs.ownsPublicUpload(userId, "ORG_LOGO", u.substring(prefix.length()))) {
			throw invalidUpload("직접 올린 로고만 쓸 수 있습니다");
		}
		return u;
	}

	/** gameTitles(여러 개)가 오면 덮어씀. game(하나)만 오면 맨 앞으로 옮기고 나머지 유지 */
	private static List<String> games(OrgForm f, List<String> current) {
		if (f.gameTitles() != null) {
			var set = new LinkedHashSet<String>();
			for (String g : f.gameTitles()) {
				set.add(game(g));
			}
			if (set.isEmpty()) {
				throw invalid("종목(gameTitles)을 하나 이상 고르세요");
			}
			return new ArrayList<>(set);
		}
		var set = new LinkedHashSet<String>();
		set.add(game(choice(f.game(), "주 종목(game)")));
		set.addAll(current);
		return new ArrayList<>(set);
	}

	static String game(String value) {
		return Game.parse(value).orElseThrow(() -> invalid("종목을 확인해 주세요")).name();
	}

	/** 폼 채널 { kind, url } → { kind, label, url }. 주소가 빈 줄은 뺌 */
	private static List<OrgLink> links(List<FormLink> links) {
		var out = new ArrayList<OrgLink>();
		for (FormLink l : links == null ? List.<FormLink>of() : links) {
			if (l == null) {
				continue;
			}
			String url = max(l.url(), 500, "links.url");
			if (url == null) {
				continue;
			}
			if (!url.matches("(?i)^https?://\\S+$")) {
				throw invalid("links.url 은 http(s) 주소여야 합니다");
			}
			String kind = need(l.kind(), 30, "links.kind");
			out.add(new OrgLink(kind, kind, url));
		}
		if (out.size() > MAX_LINKS) {
			throw invalid("links 는 " + MAX_LINKS + "개까지입니다");
		}
		return out;
	}

	private static ApiException invalidUpload(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_UPLOAD", message);
	}

	private static ApiException pending() {
		return new ApiException(HttpStatus.CONFLICT, "VERIFICATION_PENDING", "심사 중인 인증 신청이 있습니다");
	}

}
