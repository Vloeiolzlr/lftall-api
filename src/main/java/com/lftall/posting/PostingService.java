package com.lftall.posting;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.application.ApplyQuestions;
import com.lftall.application.ApplyQuestions.Question;
import com.lftall.auth.User;
import com.lftall.common.Codes.Game;
import com.lftall.common.Codes.Region;
import com.lftall.common.ListSort;
import com.lftall.common.error.ApiException;
import com.lftall.common.text.RichText;
import com.lftall.posting.PostingDtos.Block;
import com.lftall.posting.PostingDtos.JobPosting;
import com.lftall.posting.PostingDtos.JobPostingDetail;
import com.lftall.posting.PostingDtos.ManagedExtra;
import com.lftall.posting.PostingDtos.ManagedPosting;
import com.lftall.posting.PostingDtos.OrgBrief;
import com.lftall.posting.PostingDtos.Organization;
import com.lftall.posting.PostingDtos.OtherPosting;
import com.lftall.posting.PostingDtos.Page;
import com.lftall.posting.PostingDtos.PostingForm;
import com.lftall.posting.PostingDtos.PostingSection;
import com.lftall.posting.PostingDtos.Saved;
import com.lftall.posting.PostingRepository.ApplicantStats;
import com.lftall.posting.PostingRepository.ListFilter;
import com.lftall.posting.PostingRepository.MatchTarget;
import com.lftall.posting.PostingRepository.OrgData;
import com.lftall.posting.PostingRepository.PostingData;
import com.lftall.upload.FileStorage;
import com.lftall.site.AdminIps;
import com.lftall.translate.TranslationRepository.Target;
import com.lftall.translate.TranslationService;

import tools.jackson.databind.json.JsonMapper;

/**
 * 공고 (2026-10-11 결정, #11)
 * - 등록은 ORG(구단 줄이 있는 계정)만, 수정 · 삭제 · 마감 · 다시 모집은 그 공고를 올린 구단만
 * - 마감일은 날짜 + 올린 사람 시간대로 저장. 마감일 당일까지 모집하고 다음 날 0시(그 시간대)에 마감
 * - 마감일이 지난 공고는 읽을 때 CLOSED (자동 마감 작업은 나중에)
 * - 숨긴 공고 · 숨긴 구단의 공고는 올린 구단 말고는 404 · 목록에서 빠짐 · 남이 상세를 열면 조회수 +1
 * - 공고 연락처(discord · email)는 상세의 org 에, 비로그인이면 뺌 (BACKEND.md 4장)
 * - 지원서 질문(questions)은 ApplyQuestions 규칙으로 검사해서 저장, 상세에 그대로 (#102)
 * - 대신 올린 공고 (#110): 관리자만 대신 만든 구단(managed)에 등록 · 수정. 같은 폼 검사 + 지원 링크(필수, https · mailto)
 *   · 원문 링크(선택, https) · 허락 메모(필수, 관리자만). 연락처는 없어도 됨. 상세에 org.managed · 두 링크
 * - 여러 포지션 (#121): positions 1~10개 · 중복 없이 · 각 30자. position 칸은 첫 포지션.
 *   목록 ?position= · 맞는 공고는 그중 하나라도 같으면
 */
@Service
public class PostingService {

	private static final Set<String> EMPLOYMENT_TYPES = Set.of("정규", "계약", "트라이아웃", "기타");
	private static final int MAX_BLOCKS = 20;
	private static final int MAX_ITEMS = 30;
	private static final int MAX_PAGE_SIZE = 50;
	private static final int OTHER_POSTINGS = 5;
	/** 내 공고 목록의 "새 지원" — 이 시간 안에 들어온 지원 */
	private static final Duration NEW_APPLICANT_WINDOW = Duration.ofHours(24);
	private static final ApplicantStats NO_APPLICANTS = new ApplicantStats(0, false);
	private static final int MATCHES = 20;
	private static final int MAX_POSITIONS = 10;

	private final PostingRepository postings;
	private final FileStorage storage;
	private final JsonMapper json;
	private final AdminIps adminIps;
	private final TranslationService translations;

	public PostingService(PostingRepository postings, FileStorage storage, JsonMapper json, AdminIps adminIps,
			TranslationService translations) {
		this.adminIps = adminIps;
		this.translations = translations;
		this.postings = postings;
		this.storage = storage;
		this.json = json;
	}

	/** POST /api/postings */
	@Transactional
	public Saved create(PostingForm form, AuthSession viewer) {
		OrgData org = myOrg(viewer);
		if (org.hiddenAt() != null) { // 운영팀이 숨긴 구단 → 올려도 안 보이니 막음 (#193)
			throw new ApiException(HttpStatus.CONFLICT, "ORG_HIDDEN", "운영팀이 비공개 처리한 구단이라 공고를 올릴 수 없어요");
		}
		if (org.region() == null) { // 구단 정보 폼을 아직 저장 안 함 → 가입 때 이름만 있는 구단이 공고로 공개되지 않게 (#191)
			throw new ApiException(HttpStatus.CONFLICT, "ORG_PROFILE_REQUIRED", "구단 정보를 먼저 저장해 주세요");
		}
		PostingData p = new PostingData();
		p.orgId = org.id();
		fill(p, form, viewer.userId(), null, false);
		UUID id = postings.insert(p);
		translate(id, p.orgId, Boolean.TRUE.equals(form.translateEn()));
		return new Saved(id.toString());
	}

	/** PATCH /api/postings/{id} — 폼 전체를 다시 저장 (모집 상태 · 조회수는 그대로) */
	@Transactional
	public Saved update(String id, PostingForm form, AuthSession viewer) {
		PostingData p = findOwned(id, viewer);
		Instant oldClosesAt = p.closesAt;
		fill(p, form, viewer.userId(), p, false);
		postings.update(p);
		reopenIfExtended(p, oldClosesAt);
		translate(p.id, p.orgId, form.translateEn() == null ? p.translateEn : form.translateEn());
		return new Saved(p.id.toString());
	}

	/** 관리자: 대신 만든 구단에 공고 등록 (#110). 구단이 없거나 대신 만든 구단이 아니면 404 */
	@Transactional
	public Saved createManaged(UUID orgId, PostingForm form, ManagedExtra extra, UUID adminUserId) {
		OrgData org = postings.findOrg(orgId).filter(OrgData::managed).orElseThrow(ApiException::notFound);
		PostingData p = new PostingData();
		p.orgId = org.id();
		fill(p, form, adminUserId, null, true);
		managed(p, extra);
		UUID saved = postings.insert(p);
		translate(saved, p.orgId, Boolean.TRUE.equals(form.translateEn()));
		return new Saved(saved.toString());
	}

	/** 관리자: 대신 올린 공고 수정 (#110). 대신 올린 공고가 아니면 404 */
	@Transactional
	public Saved updateManaged(UUID id, PostingForm form, ManagedExtra extra, UUID adminUserId) {
		PostingData p = findManaged(id);
		Instant oldClosesAt = p.closesAt;
		fill(p, form, adminUserId, p, true);
		managed(p, extra);
		postings.update(p);
		reopenIfExtended(p, oldClosesAt);
		translate(p.id, p.orgId, form.translateEn() == null ? p.translateEn : form.translateEn());
		return new Saved(p.id.toString());
	}

	/** 관리자 수정 화면: 숨김이어도 보임 · 조회수 안 오름 · 연락처 · 허락 메모 포함 (#110) */
	@Transactional(readOnly = true)
	public ManagedPosting managedDetail(UUID id) {
		PostingData p = findManaged(id);
		OrgData org = postings.findOrg(p.orgId).orElseThrow(ApiException::notFound);
		return new ManagedPosting(detail(p, org, true), p.permissionNote);
	}

	/** DELETE /api/postings/{id} — 받은 지원도 함께 지워짐 */
	@Transactional
	public void delete(String id, AuthSession viewer) {
		PostingData p = findOwned(id, viewer);
		postings.delete(p.id);
		translations.remove(Target.POSTING, p.id);
		translations.enqueue(Target.ORG, p.orgId); // 번역 켠 공고가 없어졌으면 구단 소개 번역도 지움
	}

	/**
	 * 영어 번역 켜기 · 끄기 저장 + 번역 줄에 넣기 (#199). 켜면 저장할 때마다 줄에 넣음 (바뀐 칸만 번역됨).
	 * 구단 소개는 번역 켠 공고가 있을 때만 번역 → 구단도 줄에 넣어 다시 판단
	 */
	private void translate(UUID id, UUID orgId, boolean on) {
		postings.setTranslateEn(id, on);
		if (on) {
			translations.enqueue(Target.POSTING, id);
		} else {
			translations.remove(Target.POSTING, id);
		}
		translations.enqueue(Target.ORG, orgId);
	}

	/** PATCH /api/postings/{id}/close */
	@Transactional
	public void close(String id, AuthSession viewer) {
		postings.close(findOwned(id, viewer).id);
	}

	/** PATCH /api/postings/{id}/reopen — 마감일이 지났으면 마감일부터 바꿔야 함 */
	@Transactional
	public void reopen(String id, AuthSession viewer) {
		PostingData p = findOwned(id, viewer);
		if (p.closesAt != null && !p.closesAt.isAfter(Instant.now())) {
			throw deadlinePassed();
		}
		postings.reopen(p.id);
	}

	/** GET /api/postings?kind=&level=&game=&position=&region=&type=&status=all&q=&sort=&page=&size= */
	@Transactional(readOnly = true)
	public Page<JobPosting> list(String kind, String level, String game, String position, String region, String type,
			String status, String q, ListSort sort, int page, int size) {
		if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
			throw invalid("page 는 0 이상, size 는 1~" + MAX_PAGE_SIZE + " 입니다");
		}
		List<String> types = blank(type) ? List.of()
				: Arrays.stream(type.split(",")).map(String::strip).filter(t -> !t.isEmpty()).distinct().toList();
		if (!EMPLOYMENT_TYPES.containsAll(types)) {
			throw invalid("type 은 정규 · 계약 · 트라이아웃 · 기타 입니다");
		}
		String query = blank(q) ? null : q.strip();
		if (query != null && query.length() > 100) {
			throw invalid("검색어는 100자까지입니다");
		}
		var filter = new ListFilter(
				blank(kind) ? null : kind(kind),
				blank(level) || "all".equals(level) ? null : level(level),
				blank(game) || "all".equals(game) ? null : game(game),
				blank(position) || "all".equals(position) ? null : position.strip(),
				blank(region) || "all".equals(region) ? null : region(region),
				types, "all".equals(status), query);
		List<JobPosting> content = postings.search(filter, sort, page, size).stream().map(p -> toJobPosting(p, false))
				.toList();
		return new Page<>(content, page, size, postings.count(filter));
	}

	/** GET /api/postings/{id} */
	@Transactional
	public JobPostingDetail get(String id, AuthSession viewer) {
		PostingData p = postings.findById(uuid(id)).orElseThrow(ApiException::notFound);
		OrgData org = postings.findOrg(p.orgId).orElseThrow(ApiException::notFound);
		boolean owner = viewer != null && viewer.userId().equals(p.ownerUserId);
		if ((p.hiddenAt != null || org.hiddenAt() != null) && !owner) {
			throw ApiException.notFound();
		}
		if (!owner && !adminIps.skip(viewer)) { // 관리자 계정 · IP 는 안 셈 (#195)
			postings.addView(p.id);
			p.views++;
		}
		return detail(p, org, viewer != null);
	}

	/** 상세 응답. showContact = 공고 연락처를 넣음 (로그인했을 때) */
	private JobPostingDetail detail(PostingData p, OrgData org, boolean showContact) {
		var orgOut = new Organization(org.id().toString(), org.name(),
				org.games().stream().map(g -> Game.valueOf(g).label()).toList(),
				org.region() == null ? null : Region.valueOf(org.region()).label(), org.logoUrl(), org.verified(),
				org.founded(), null, null,
				showContact ? p.contactDiscord : null, showContact ? p.contactEmail : null,
				org.managed() ? true : null);
		List<OtherPosting> others = postings.others(p.orgId, p.id, OTHER_POSTINGS).stream()
				.map(o -> new OtherPosting(o.id.toString(), o.title, o.position, o.positions, o.employmentType,
						o.deadline, o.status))
				.toList();
		return new JobPostingDetail(p.id.toString(), orgOut, p.title, Game.valueOf(p.game).label(), p.kind,
				p.position, p.positions, p.requiredTier, p.employmentType, p.employmentDetail, p.level,
				Region.valueOf(p.region).label(), p.description, p.status, p.deadline, p.createdAt, sections(p.sectionsJson), p.views, others,
				questions(p.questionsJson), org.managed() ? p.sourceUrl : null,
				org.managed() ? p.externalApplyUrl : null, p.translateEn);
	}

	/** GET /api/orgs/me/postings — 마감 · 숨김 포함 전체, 조회수 · 지원 집계(취소 제외 수 · 24시간 안 새 지원) 포함 */
	@Transactional(readOnly = true)
	public List<JobPosting> myPostings(AuthSession viewer) {
		UUID orgId = myOrg(viewer).id();
		var stats = postings.applicantStats(orgId, Instant.now().minus(NEW_APPLICANT_WINDOW));
		return postings.findByOrg(orgId).stream().map(p -> {
			var s = stats.getOrDefault(p.id, NO_APPLICANTS);
			return withApplicants(toJobPosting(p, true), s);
		}).toList();
	}

	/**
	 * GET /api/orgs/{id}/postings — 구단 공개 프로필의 공고. 누구나 · 마감 포함 · 조회수 없음, 최근 등록순.
	 * 숨긴 공고는 올린 구단만 보이고, 숨긴 구단은 본인 말고 404
	 */
	@Transactional(readOnly = true)
	public List<JobPosting> orgPostings(String orgId, AuthSession viewer) {
		OrgData org = postings.findOrg(uuid(orgId)).orElseThrow(ApiException::notFound);
		boolean owner = viewer != null && viewer.userId().equals(org.ownerUserId());
		if (org.hiddenAt() != null && !owner) {
			throw ApiException.notFound();
		}
		return postings.findByOrg(org.id()).stream().filter(p -> owner || p.hiddenAt == null)
				.map(p -> toJobPosting(p, false)).toList();
	}

	/** GET /api/players/{id}/matches — {id} 자리에 me 도 됨 */
	@Transactional(readOnly = true)
	public List<JobPosting> matches(String id, AuthSession viewer) {
		MatchTarget t;
		if ("me".equals(id)) {
			if (viewer == null) {
				throw ApiException.unauthorized();
			}
			t = postings.findMatchTargetByUser(viewer.userId()).orElseThrow(ApiException::notFound);
		}
		else {
			t = postings.findMatchTarget(uuid(id)).orElseThrow(ApiException::notFound);
		}
		boolean owner = viewer != null && viewer.userId().equals(t.userId());
		if (t.hiddenAt() != null && !owner) {
			throw ApiException.notFound();
		}
		if (t.game() == null || t.level() == null || t.region() == null) {
			return List.of(); // 프로필을 아직 안 채움
		}
		return postings.matches(t, MATCHES).stream().map(p -> toJobPosting(p, false)).toList();
	}

	// ─────────── 안쪽 ───────────

	/** 로그인한 구단. ORG 가 아니거나 구단 줄이 없으면 403 NOT_ORG */
	private OrgData myOrg(AuthSession viewer) {
		if (viewer.role() != User.Role.ORG) {
			throw notOrg();
		}
		return postings.findOrgByOwner(viewer.userId()).orElseThrow(PostingService::notOrg);
	}

	/** 내 구단 공고만. 없으면 404, 남의 것이면 403 NOT_POSTING_OWNER */
	private PostingData findOwned(String id, AuthSession viewer) {
		PostingData p = postings.findById(uuid(id)).orElseThrow(ApiException::notFound);
		if (viewer.role() != User.Role.ORG || !viewer.userId().equals(p.ownerUserId)) {
			throw new ApiException(HttpStatus.FORBIDDEN, "NOT_POSTING_OWNER", "우리 구단 공고만 바꿀 수 있습니다");
		}
		return p;
	}

	/** 수정 저장 뒤: 마감일이 지나서 닫힌 공고인데 마감일을 미뤘거나 상시로 바꿨으면 다시 모집 (#140) */
	private void reopenIfExtended(PostingData p, Instant oldClosesAt) {
		if (oldClosesAt != null && !oldClosesAt.equals(p.closesAt)) {
			postings.reopenIfExpiryClosed(p.id, oldClosesAt);
		}
	}

	/** 대신 올린 공고만. 없거나 일반 구단 공고면 404 */
	private PostingData findManaged(UUID id) {
		return postings.findById(id).filter(p -> p.orgManaged).orElseThrow(ApiException::notFound);
	}

	/** 대신 올린 공고 칸 검사 → p 에 채움 */
	private static void managed(PostingData p, ManagedExtra extra) {
		if (extra == null) {
			throw invalid("지원 링크 · 허락 메모를 보내 주세요");
		}
		p.externalApplyUrl = need(extra.externalApplyUrl(), 500, "지원 링크(externalApplyUrl)");
		if (!p.externalApplyUrl.matches("(?i)^(https?://|mailto:)\\S+$")) {
			throw invalid("지원 링크(externalApplyUrl)는 http(s) 주소나 mailto: 메일 주소여야 합니다");
		}
		p.sourceUrl = max(extra.sourceUrl(), 500, "원문 링크(sourceUrl)");
		if (p.sourceUrl != null && !p.sourceUrl.matches("(?i)^https?://\\S+$")) {
			throw invalid("원문 링크(sourceUrl)는 http(s) 주소여야 합니다");
		}
		p.permissionNote = need(extra.permissionNote(), 500, "허락 메모(permissionNote)");
	}

	/**
	 * 폼 값 검사 → p 에 채움. userId = 올리는 사람 (마감일 시간대 · 이미지 주인), before = 수정 전 공고 (등록이면 null),
	 * managed = 대신 올린 공고 (연락처 없어도 됨)
	 */
	private void fill(PostingData p, PostingForm f, UUID userId, PostingData before, boolean managed) {
		p.title = need(f.title(), 100, "공고 제목(title)");
		p.level = level(need(f.level(), 10, "레벨(level)"));
		p.game = game(choice(f.game(), "게임(game)"));
		p.kind = f.kind() == null ? "PLAYER" : kind(f.kind());
		p.positions = positions(f, "STAFF".equals(p.kind) ? "직무" : "포지션");
		p.position = p.positions.getFirst();
		// 선수 공고는 요구 티어, 스태프 공고는 요구 경력이 requiredTier 자리에
		p.requiredTier = "STAFF".equals(p.kind) ? max(f.career(), 30, "career")
				: "all".equals(strip(f.tier())) ? null : max(f.tier(), 30, "tier");
		p.employmentType = need(f.employmentType(), 10, "고용 형태(employmentType)");
		if (!EMPLOYMENT_TYPES.contains(p.employmentType)) {
			throw invalid("고용 형태(employmentType)는 정규 · 계약 · 트라이아웃 · 기타 중 하나입니다");
		}
		// '기타' 면 직접 쓴 내용 필수 (200자까지), 다른 고용 형태면 버림
		p.employmentDetail = "기타".equals(p.employmentType)
				? need(f.employmentDetail(), 200, "고용 형태 직접 입력(employmentDetail)")
				: null;
		p.region = region(choice(f.region(), "지역(region)"));
		deadline(p, f, userId, before);

		p.contactDiscord = max(f.discord(), 100, "discord");
		p.contactEmail = max(f.email(), 254, "email");
		if (p.contactDiscord == null && p.contactEmail == null && !managed) {
			throw invalid("디스코드나 이메일 중 하나는 반드시 남겨주세요");
		}
		if (p.contactEmail != null && !p.contactEmail.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
			throw invalid("이메일 형식이 아닙니다");
		}

		List<PostingSection> sections = sections(f.blocks(), userId,
				before == null ? List.of() : sections(before.sectionsJson));
		p.sectionsJson = json.writeValueAsString(sections);
		// 질문이 빠진 요청(옛 화면)은 원래 질문 그대로
		p.questionsJson = f.questions() != null ? json.writeValueAsString(ApplyQuestions.questions(f.questions()))
				: before != null ? before.questionsJson : "[]";
		// 목록 카드 설명 = 첫 문단 블록 앞 200자 (편집기 글은 태그를 뺀 보이는 글, #136)
		p.description = sections.stream().filter(s -> "text".equals(s.kind())).findFirst()
				.map(s -> RichText.preview(s.body(), 200)).orElse("");
	}

	/** positions(여러 개) — 빠지면 예전 화면처럼 position 하나. "all" · 빈 값은 버리고, 순서는 보낸 대로 */
	private static List<String> positions(PostingForm f, String label) {
		if (f.positions() == null) {
			return List.of(need(choice(f.position(), label + "(position)"), 30, "position"));
		}
		List<String> out = new ArrayList<>();
		for (String v : f.positions()) {
			String t = max(v, 30, "positions");
			if (t != null && !"all".equals(t) && !out.contains(t)) {
				out.add(t);
			}
		}
		if (out.isEmpty()) {
			throw invalid(label + "(positions) 을 하나 이상 선택하세요");
		}
		if (out.size() > MAX_POSITIONS) {
			throw invalid(label + "(positions) 는 " + MAX_POSITIONS + "개까지입니다");
		}
		return List.copyOf(out);
	}

	/** always 거나 비었으면 상시모집. 마감일 자정 = 다음 날 0시(올린 사람 시간대) → closes_at */
	private void deadline(PostingData p, PostingForm f, UUID userId, PostingData before) {
		String d = strip(f.deadline());
		if (Boolean.TRUE.equals(f.always()) || d == null) {
			p.deadline = null;
			p.deadlineTz = null;
			p.closesAt = null;
			return;
		}
		LocalDate date;
		try {
			date = LocalDate.parse(d);
		}
		catch (DateTimeParseException e) {
			throw invalid("마감일(deadline)은 2026-10-31 형식입니다");
		}
		if (before != null && date.equals(before.deadline)) {
			return; // 그대로 — 이미 지났어도 다른 항목은 고칠 수 있게
		}
		String tz = postings.userTimezone(userId);
		Instant closesAt = date.plusDays(1).atStartOfDay(ZoneId.of(tz)).toInstant();
		if (!closesAt.isAfter(Instant.now())) {
			throw deadlinePassed();
		}
		p.deadline = date;
		p.deadlineTz = tz;
		p.closesAt = closesAt;
	}

	/** 폼 블록 → 저장할 섹션. 화면처럼 제목 · 내용이 빈 블록은 버림. 이미지는 내가 POSTING_IMAGE 로 올린 것만 */
	private List<PostingSection> sections(List<Block> blocks, UUID userId, List<PostingSection> before) {
		if (blocks == null) {
			return List.of();
		}
		if (blocks.size() > MAX_BLOCKS) {
			throw invalid("상세 설명 블록은 " + MAX_BLOCKS + "개까지입니다");
		}
		var out = new ArrayList<PostingSection>();
		for (Block b : blocks) {
			if (b == null) {
				continue;
			}
			String heading = max(b.heading(), 100, "blocks.heading");
			String kind = b.kind() != null ? b.kind() : b.imageUrl() != null ? "image" : b.items() != null ? "list" : "text";
			switch (kind) {
				case "text" -> {
					// 편집기 HTML 은 허용 태그만 남기고, 5000자는 보이는 글자로 셈 (#136)
					String body = RichText.clean(b.body(), 5000, "blocks.body");
					if (heading != null && body != null) {
						out.add(new PostingSection(heading, kind, null, body, null, null));
					}
				}
				case "list" -> {
					List<String> items = b.items() == null ? List.of()
							: b.items().stream().map(PostingService::strip).filter(Objects::nonNull).toList();
					if (items.size() > MAX_ITEMS) {
						throw invalid("blocks.items 는 " + MAX_ITEMS + "개까지입니다");
					}
					items.forEach(i -> max(i, 300, "blocks.items"));
					if (heading != null && !items.isEmpty()) {
						out.add(new PostingSection(heading, kind, items, null, null, null));
					}
				}
				case "image" -> {
					String url = max(b.imageUrl(), 500, "blocks.imageUrl");
					String caption = max(b.caption(), 200, "blocks.caption");
					if (heading != null && url != null) {
						boolean kept = before.stream().anyMatch(s -> url.equals(s.imageUrl()));
						if (!kept) {
							checkUpload(url, userId);
						}
						out.add(new PostingSection(heading, kind, null, null, url, caption));
					}
				}
				default -> throw invalid("blocks.kind 는 text · list · image 중 하나입니다");
			}
		}
		return out;
	}

	private void checkUpload(String url, UUID userId) {
		String prefix = storage.publicUrl("");
		boolean ok = url.startsWith(prefix)
				&& postings.ownsUpload(userId, "POSTING_IMAGE", url.substring(prefix.length()));
		if (!ok) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_UPLOAD", "직접 올린 이미지만 쓸 수 있습니다");
		}
	}

	private List<PostingSection> sections(String sectionsJson) {
		return List.of(json.readValue(sectionsJson, PostingSection[].class));
	}

	private List<Question> questions(String questionsJson) {
		return List.of(json.readValue(questionsJson, Question[].class));
	}

	private static JobPosting toJobPosting(PostingData p, boolean withViews) {
		return new JobPosting(p.id.toString(),
				new OrgBrief(p.orgId.toString(), p.orgName, p.orgLogoUrl, p.orgVerified, p.orgManaged ? true : null),
				p.title, Game.valueOf(p.game).label(), p.kind, p.position, p.positions, p.requiredTier, p.employmentType,
				p.employmentDetail, p.level, Region.valueOf(p.region).label(), p.description, p.status, p.deadline, p.createdAt,
				withViews ? p.views : null, null, null);
	}

	/** 내 공고 목록에만 붙는 지원 집계 */
	private static JobPosting withApplicants(JobPosting j, ApplicantStats s) {
		return new JobPosting(j.postingId(), j.org(), j.title(), j.gameTitle(), j.kind(), j.position(),
				j.positions(), j.requiredTier(), j.employmentType(), j.employmentDetail(), j.level(), j.region(), j.description(), j.status(),
				j.deadline(), j.createdAt(), j.views(), s.count(), s.hasNew());
	}

	private static UUID uuid(String id) {
		try {
			return UUID.fromString(id);
		}
		catch (IllegalArgumentException e) {
			throw ApiException.notFound();
		}
	}

	private static String game(String v) {
		return Game.parse(v).orElseThrow(() -> invalid("게임(game)을 확인해 주세요")).name();
	}

	private static String region(String v) {
		return Region.parse(v).orElseThrow(() -> invalid("지역(region)을 확인해 주세요")).name();
	}

	private static String level(String v) {
		if (!"PRO".equals(v) && !"AMATEUR".equals(v)) {
			throw invalid("레벨(level)은 PRO · AMATEUR 중 하나입니다");
		}
		return v;
	}

	private static String kind(String v) {
		if (!"PLAYER".equals(v) && !"STAFF".equals(v)) {
			throw invalid("공고 종류(kind)는 PLAYER · STAFF 중 하나입니다");
		}
		return v;
	}

	/** 고르는 칸: 비었거나 "all" 이면 400 */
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

	/** 앞뒤 공백 자르고 빈 값은 null. 길이 넘으면 400 */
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

	private static boolean blank(String v) {
		return v == null || v.isBlank();
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

	private static ApiException notOrg() {
		return new ApiException(HttpStatus.FORBIDDEN, "NOT_ORG", "구단 계정만 공고를 올릴 수 있습니다");
	}

	private static ApiException deadlinePassed() {
		return new ApiException(HttpStatus.BAD_REQUEST, "DEADLINE_PASSED", "마감일이 이미 지났습니다. 마감일을 바꿔 주세요");
	}

}
