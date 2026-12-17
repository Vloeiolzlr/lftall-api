package com.lftall.posting;

import static com.lftall.common.Ids.uuid;
import static com.lftall.common.Texts.blank;
import static com.lftall.common.error.ApiException.invalid;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.application.ApplyQuestions;
import com.lftall.application.ApplyQuestions.Question;
import com.lftall.common.Codes.Game;
import com.lftall.common.Codes.Region;
import com.lftall.common.ListSort;
import com.lftall.common.error.ApiException;
import com.lftall.posting.PostingDtos.JobPosting;
import com.lftall.posting.PostingDtos.JobPostingDetail;
import com.lftall.posting.PostingDtos.OrgBrief;
import com.lftall.posting.PostingDtos.Organization;
import com.lftall.posting.PostingDtos.OtherPosting;
import com.lftall.posting.PostingDtos.Page;
import com.lftall.posting.PostingRepository.ApplicantStats;
import com.lftall.posting.PostingRepository.ListFilter;
import com.lftall.posting.PostingRepository.MatchTarget;
import com.lftall.posting.PostingRepository.OrgData;
import com.lftall.posting.PostingRepository.PostingData;
import com.lftall.site.ViewCounter;

import tools.jackson.databind.json.JsonMapper;

/**
 * 공고 목록 · 상세 · 구단별 공고 · 맞는 공고 (#11)
 * - 숨긴 공고 · 숨긴 구단의 공고는 올린 구단 말고는 404 · 목록에서 빠짐 · 남이 상세를 열면 조회수 +1
 * - 공고 연락처(discord · email)는 상세의 org 에, 비로그인이면 뺌 (BACKEND.md 4장)
 * - 목록 ?position= · 맞는 공고는 여러 포지션 중 하나라도 같으면 (#121)
 */
@Service
public class PostingQueryService {

	private static final int MAX_PAGE_SIZE = 50;
	private static final int OTHER_POSTINGS = 5;
	/** 내 공고 목록의 "새 지원" — 이 시간 안에 들어온 지원 */
	private static final Duration NEW_APPLICANT_WINDOW = Duration.ofHours(24);
	private static final ApplicantStats NO_APPLICANTS = new ApplicantStats(0, false);
	private static final int MATCHES = 20;

	private final PostingRepository postings;
	private final PostingForms forms;
	private final JsonMapper json;
	private final ViewCounter viewCounter;

	public PostingQueryService(PostingRepository postings, PostingForms forms, JsonMapper json, ViewCounter viewCounter) {
		this.postings = postings;
		this.forms = forms;
		this.json = json;
		this.viewCounter = viewCounter;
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
		if (!PostingForms.EMPLOYMENT_TYPES.containsAll(types)) {
			throw invalid("type 은 정규 · 계약 · 트라이아웃 · 기타 입니다");
		}
		String query = blank(q) ? null : q.strip();
		if (query != null && query.length() > 100) {
			throw invalid("검색어는 100자까지입니다");
		}
		var filter = new ListFilter(
				blank(kind) ? null : PostingForms.kind(kind),
				blank(level) || "all".equals(level) ? null : PostingForms.level(level),
				blank(game) || "all".equals(game) ? null : PostingForms.game(game),
				blank(position) || "all".equals(position) ? null : position.strip(),
				blank(region) || "all".equals(region) ? null : PostingForms.region(region),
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
		if (viewCounter.count(viewer, owner, () -> postings.addView(p.id))) {
			p.views++;
		}
		return detail(p, org, viewer != null);
	}

	/** 상세 응답. showContact = 공고 연락처를 넣음 (로그인했을 때) */
	JobPostingDetail detail(PostingData p, OrgData org, boolean showContact) {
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
		return new JobPostingDetail(p.id.toString(), orgOut, p.title, Game.valueOf(p.game).label(), p.kind.name(),
				p.position, p.positions, p.requiredTier, p.employmentType, p.employmentDetail, p.level,
				Region.valueOf(p.region).label(), p.description, p.status, p.deadline, p.createdAt, forms.sections(p.sectionsJson), p.views, others,
				questions(p.questionsJson), org.managed() ? p.sourceUrl : null,
				org.managed() ? p.externalApplyUrl : null, p.translateEn);
	}

	/** GET /api/orgs/me/postings — 마감 · 숨김 포함 전체, 조회수 · 지원 집계(취소 제외 수 · 24시간 안 새 지원) 포함 */
	@Transactional(readOnly = true)
	public List<JobPosting> myPostings(AuthSession viewer) {
		UUID orgId = forms.myOrg(viewer).id();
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

	private List<Question> questions(String questionsJson) {
		return List.of(json.readValue(questionsJson, Question[].class));
	}

	private static JobPosting toJobPosting(PostingData p, boolean withViews) {
		return new JobPosting(p.id.toString(),
				new OrgBrief(p.orgId.toString(), p.orgName, p.orgLogoUrl, p.orgVerified, p.orgManaged ? true : null),
				p.title, Game.valueOf(p.game).label(), p.kind.name(), p.position, p.positions, p.requiredTier, p.employmentType,
				p.employmentDetail, p.level, Region.valueOf(p.region).label(), p.description, p.status, p.deadline, p.createdAt,
				withViews ? p.views : null, null, null);
	}

	/** 내 공고 목록에만 붙는 지원 집계 */
	private static JobPosting withApplicants(JobPosting j, ApplicantStats s) {
		return new JobPosting(j.postingId(), j.org(), j.title(), j.gameTitle(), j.kind(), j.position(),
				j.positions(), j.requiredTier(), j.employmentType(), j.employmentDetail(), j.level(), j.region(), j.description(), j.status(),
				j.deadline(), j.createdAt(), j.views(), s.count(), s.hasNew());
	}

}
