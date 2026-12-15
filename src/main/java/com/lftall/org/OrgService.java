package com.lftall.org;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.auth.User;
import com.lftall.common.Codes.Game;
import com.lftall.common.Codes.Region;
import com.lftall.common.error.ApiException;
import com.lftall.common.text.RichText;
import com.lftall.org.OrgDtos.FormLink;
import com.lftall.org.OrgDtos.OrgForm;
import com.lftall.org.OrgDtos.OrgLink;
import com.lftall.org.OrgDtos.OrgListItem;
import com.lftall.org.OrgDtos.OrgProfile;
import com.lftall.org.OrgDtos.OrgSection;
import com.lftall.org.OrgDtos.OrgSummary;
import com.lftall.org.OrgDtos.Page;
import com.lftall.org.OrgRepository.LastVerification;
import com.lftall.org.OrgRepository.ListFilter;
import com.lftall.org.OrgRepository.OrgData;
import com.lftall.translate.TranslationRepository.Target;
import com.lftall.translate.TranslationService;
import com.lftall.upload.FileStorage;

import tools.jackson.databind.json.JsonMapper;

/**
 * 구단 정보 · 인증 신청 (2026-10-12 결정, #15)
 * - 구단 줄은 ORG 가입 때 만들어짐 → POST /api/orgs 는 그 줄을 채움 (PLAYER 는 403 NOT_ORG, 역할 바꾸기 없음)
 * - 수정은 본인 구단만 (403 NOT_ORG_OWNER) · 로고는 내가 ORG_LOGO 로 올린 파일만 (400 INVALID_UPLOAD)
 * - 게임: gameTitles 가 오면 덮어씀, game 하나만 오면 대표(맨 앞)로 옮기고 나머지는 유지
 * - 인증 신청: verify BUSINESS · LEAGUE + 내가 VERIFY_DOC 로 올린 서류. 대기 중이면 409, 반려 + 재제출 불가면 409,
 *   이미 인증된 구단도 409 (7-12 — 바꿀 게 있으면 문의). 막히면 구단 정보 저장도 같이 취소 (한 트랜잭션)
 * - 목록(7-12): 인증 안 된 구단도 보임(verified 로 구분) · 숨긴 구단 · 등록 전 구단은 뺌 · 모집 중 공고 많은 순
 * - 공개 프로필: 숨긴 구단은 본인 말고 404 · 비로그인이면 discord · email 뺌 · 인증 서류는 안 넣음
 * - 승인 · 반려(관리자)는 6단계
 * - 관리자 수정 (#100): 회원 관리에서 같은 칸 전부, 인증 신청 칸은 무시, 로고는 지우기만 (새 파일로 바꾸면 400)
 * - 대신 만든 구단 (#110): 관리자가 만들고 고침. 같은 칸 검사, 연락처(discord · email)는 안 받음(공개 links 만),
 *   로고는 그 관리자가 ORG_LOGO 로 올린 파일, 인증 신청 없음. 목록 · 프로필에 managed 표시, 인증 표시 없음
 */
@Service
public class OrgService {

	private static final int MAX_LINKS = 10;
	private static final int MAX_PAGE_SIZE = 50;
	private static final List<String> LEAGUES = List.of("TIER1", "TIER2", "AMATEUR");
	private static final Map<String, String> DOC_TYPES = Map.of("BUSINESS", "사업자등록증", "LEAGUE", "리그 참가 확인 자료");
	private static final Map<String, String> REF_KEYS = Map.of("BUSINESS", "사업자등록번호", "LEAGUE", "리그 · 시즌");

	private final OrgRepository orgs;
	private final FileStorage storage;
	private final JsonMapper json;
	private final String verifyDocPrefix;
	private final TranslationService translations;

	public OrgService(OrgRepository orgs, FileStorage storage, JsonMapper json,
			@Value("${lftall.api-url}") String apiUrl, TranslationService translations) {
		this.translations = translations;
		this.orgs = orgs;
		this.storage = storage;
		this.json = json;
		this.verifyDocPrefix = apiUrl.replaceAll("/+$", "") + "/api/admin/uploads/";
	}

	/** GET /api/orgs?game=&level=&q=&page=&size= — 누구나 */
	@Transactional(readOnly = true)
	public Page<OrgListItem> list(String game, String level, String q, int page, int size) {
		if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
			throw invalid("page 는 0 이상, size 는 1~" + MAX_PAGE_SIZE + " 입니다");
		}
		String g = strip(game);
		String l = strip(level);
		if (l != null && !"all".equals(l) && !List.of("PRO", "AMATEUR").contains(l)) {
			throw invalid("level 은 PRO · AMATEUR 입니다");
		}
		String query = strip(q);
		if (query != null && query.length() > 100) {
			throw invalid("검색어는 100자까지입니다");
		}
		var filter = new ListFilter(g == null || "all".equals(g) ? null : game(g), "all".equals(l) ? null : l, query);
		var content = orgs.search(filter, page, size).stream().map(r -> {
			OrgData o = r.org();
			return new OrgListItem(o.id.toString(), o.name, Region.valueOf(o.region).label(), gameLabels(o), o.verified,
					o.logoUrl, o.level, r.openPostings(), o.managed ? true : null);
		}).toList();
		return new Page<>(content, page, size, orgs.count(filter));
	}

	/** GET /api/orgs/me */
	@Transactional(readOnly = true)
	public OrgSummary me(AuthSession viewer) {
		OrgData o = myOrg(viewer);
		boolean hidden = o.hiddenAt != null;
		return new OrgSummary(o.id.toString(), o.name, o.region == null ? "" : Region.valueOf(o.region).label(),
				gameLabels(o), o.verified, o.logoUrl, verification(o), hidden ? true : null,
				hidden ? o.hiddenReason : null);
	}

	/** 관리자 구단 숨김 · 해제 대상 (#193). 숨김 상태는 바꾸기 전 값 */
	public record HideTarget(UUID orgId, String name, Instant hiddenAt, String hiddenReason) {
	}

	/** 회원(구단 계정)의 구단. 없으면 404 */
	@Transactional(readOnly = true)
	public HideTarget hideTarget(UUID ownerUserId) {
		OrgData o = orgs.findByOwner(ownerUserId).orElseThrow(ApiException::notFound);
		return new HideTarget(o.id, o.name, o.hiddenAt, o.hiddenReason);
	}

	/** 숨김 (#193). 이미 숨겼으면 409 ALREADY_HIDDEN */
	@Transactional
	public void hide(UUID orgId, String reason) {
		if (orgs.hide(orgId, reason) == 0) {
			throw new ApiException(HttpStatus.CONFLICT, "ALREADY_HIDDEN", "이미 숨긴 구단입니다");
		}
	}

	/** 다시 보이기 (#193). 숨긴 게 아니면 409 NOT_HIDDEN */
	@Transactional
	public void unhide(UUID orgId) {
		if (orgs.unhide(orgId) == 0) {
			throw new ApiException(HttpStatus.CONFLICT, "NOT_HIDDEN", "숨긴 구단이 아닙니다");
		}
	}

	/** 인증 배지가 있으면 VERIFIED, 없으면 마지막 신청 상태 (PENDING · REJECTED), 낸 적 없으면 NONE */
	private String verification(OrgData o) {
		if (o.verified) {
			return "VERIFIED";
		}
		return orgs.lastVerification(o.id).map(v -> "APPROVED".equals(v.status()) ? "VERIFIED" : v.status())
				.orElse("NONE");
	}

	private static List<String> gameLabels(OrgData o) {
		return o.games.stream().map(g -> Game.valueOf(g).label()).toList();
	}

	/** GET /api/orgs/{id} ({id} 자리에 me 도 됨) */
	@Transactional(readOnly = true)
	public OrgProfile get(String id, AuthSession viewer) {
		OrgData o = find(id, viewer);
		boolean owner = viewer != null && viewer.userId().equals(o.ownerUserId);
		if (o.hiddenAt != null && !owner) {
			throw ApiException.notFound();
		}
		return profile(o, viewer != null);
	}

	/** showContact = 로그인했으면 디스코드 · 이메일 */
	private OrgProfile profile(OrgData o, boolean showContact) {
		return new OrgProfile(o.id.toString(), o.name, o.verified, o.level,
				o.games.isEmpty() ? null : Game.valueOf(o.games.get(0)).label(), gameLabels(o), o.region, o.founded, o.league,
				o.rosterSize, o.staffSize, o.intro, showContact ? o.discord : null, showContact ? o.email : null,
				o.logoUrl, List.of(json.readValue(o.sectionsJson, OrgSection[].class)),
				List.of(json.readValue(o.linksJson, OrgLink[].class)), o.managed ? true : null);
	}

	/** POST /api/orgs — ORG 가입 때 만든 내 구단 줄을 채움 */
	@Transactional
	public String register(AuthSession viewer, OrgForm form) {
		return save(myOrg(viewer), viewer.userId(), form, false);
	}

	/** PATCH /api/orgs/{id} — 본인 구단만 */
	@Transactional
	public String update(String id, AuthSession viewer, OrgForm form) {
		OrgData o = find(id, viewer);
		if (viewer.role() != User.Role.ORG) {
			throw notOrg();
		}
		if (!viewer.userId().equals(o.ownerUserId)) {
			throw new ApiException(HttpStatus.FORBIDDEN, "NOT_ORG_OWNER", "내 구단만 수정할 수 있습니다");
		}
		return save(o, viewer.userId(), form, false);
	}

	/** 관리자 회원 관리 — 그 회원의 구단 (연락처까지, 숨김이어도). 구단이 아니면 빈 값 (#100) */
	@Transactional(readOnly = true)
	public Optional<OrgProfile> adminGet(UUID ownerUserId) {
		return orgs.findByOwner(ownerUserId).map(o -> profile(o, true));
	}

	/** 관리자 회원 관리 — 구단 수정과 같은 칸 · 같은 검사, 인증 신청은 안 함, 로고는 지우기만 (#100) */
	@Transactional
	public OrgProfile adminUpdate(UUID ownerUserId, OrgForm form) {
		OrgData o = orgs.findByOwner(ownerUserId).orElseThrow(ApiException::notFound);
		save(o, ownerUserId, form, true);
		return profile(orgs.findById(o.id).orElseThrow(), true);
	}

	/** 관리자: 대신 만든 구단 만들기 (#110). adminUserId = 로고를 올린 관리자 */
	@Transactional
	public String managedCreate(OrgForm form, UUID adminUserId) {
		String name = need(form == null ? null : form.name(), 50, "구단명(name)");
		OrgData o = orgs.findById(orgs.insertManaged(name)).orElseThrow();
		return save(o, adminUserId, form, true);
	}

	/** 관리자: 대신 만든 구단 고치기 (#110). 대신 만든 구단이 아니면 404 */
	@Transactional
	public OrgProfile managedUpdate(UUID orgId, OrgForm form, UUID adminUserId) {
		OrgData o = orgs.findById(orgId).filter(x -> x.managed).orElseThrow(ApiException::notFound);
		save(o, adminUserId, form, true);
		return profile(orgs.findById(o.id).orElseThrow(), true);
	}

	/** 관리자: 대신 만든 구단 전부 (#110) — 숨김 포함, 최근 만든 순 */
	@Transactional(readOnly = true)
	public List<OrgProfile> managedList() {
		return orgs.findManaged().stream().map(o -> profile(o, true)).toList();
	}

	// ─────────── 안쪽 ───────────

	/** byAdmin = 관리자 수정 (인증 신청 안 함, 로고는 지우기만 — 대신 만든 구단은 관리자가 올린 로고도 됨) */
	private String save(OrgData o, UUID userId, OrgForm f, boolean byAdmin) {
		if (f == null) {
			throw invalid("구단 정보를 보내 주세요");
		}
		o.name = need(f.name(), 50, "구단명(name)");
		o.games = games(f, o.games);
		o.league = choice(f.league(), "소속 리그(league)");
		if (!LEAGUES.contains(o.league)) {
			throw invalid("소속 리그(league)는 TIER1 · TIER2 · AMATEUR 중 하나입니다");
		}
		o.level = "AMATEUR".equals(o.league) ? "AMATEUR" : "PRO"; // 보낸 level 은 무시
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
		if (last != null && "PENDING".equals(last.status())) {
			throw pending();
		}
		boolean rejected = last != null && "REJECTED".equals(last.status());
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

	private static String game(String value) {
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

	private OrgData find(String id, AuthSession viewer) {
		if ("me".equals(id)) {
			if (viewer == null) {
				throw ApiException.unauthorized();
			}
			return myOrg(viewer);
		}
		UUID uuid;
		try {
			uuid = UUID.fromString(id);
		}
		catch (IllegalArgumentException e) {
			throw ApiException.notFound();
		}
		return orgs.findById(uuid).orElseThrow(ApiException::notFound);
	}

	/** 로그인한 구단. ORG 가 아니거나 구단 줄이 없으면 403 NOT_ORG */
	private OrgData myOrg(AuthSession viewer) {
		if (viewer == null) {
			throw ApiException.unauthorized();
		}
		if (viewer.role() != User.Role.ORG) {
			throw notOrg();
		}
		return orgs.findByOwner(viewer.userId()).orElseThrow(OrgService::notOrg);
	}

	/** "all"(미선택) · 빈 값이면 400 */
	private static String choice(String v, String name) {
		String t = strip(v);
		if (t == null || "all".equals(t)) {
			throw invalid(name + " 을 선택하세요");
		}
		return t;
	}

	private static String need(String v, int maxLength, String name) {
		String t = max(v, maxLength, name);
		if (t == null) {
			throw invalid(name + " 을 입력해 주세요");
		}
		return t;
	}

	/** 앞뒤 공백 자르고 길이 확인. 비면 null */
	private static String max(String v, int maxLength, String name) {
		String t = strip(v);
		if (t != null && t.length() > maxLength) {
			throw invalid(name + " 는 " + maxLength + "자까지입니다");
		}
		return t;
	}

	private static String strip(String v) {
		if (v == null) {
			return null;
		}
		String t = v.strip();
		return t.isEmpty() ? null : t;
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

	private static ApiException invalidUpload(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_UPLOAD", message);
	}

	private static ApiException pending() {
		return new ApiException(HttpStatus.CONFLICT, "VERIFICATION_PENDING", "심사 중인 인증 신청이 있습니다");
	}

	private static ApiException notOrg() {
		return new ApiException(HttpStatus.FORBIDDEN, "NOT_ORG", "구단 계정만 쓸 수 있습니다");
	}

}
