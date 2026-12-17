package com.lftall.clan;

import static com.lftall.common.Ids.uuid;
import static com.lftall.common.Texts.blank;
import static com.lftall.common.error.ApiException.invalid;

import java.util.List;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.clan.ClanRepository.ClanRow;
import com.lftall.clan.RecruitDtos.BriefTeam;
import com.lftall.clan.RecruitDtos.MyClanRole;
import com.lftall.clan.RecruitDtos.MyRecruitRow;
import com.lftall.clan.RecruitDtos.RecruitClanBrief;
import com.lftall.clan.RecruitDtos.RecruitDetail;
import com.lftall.clan.RecruitDtos.RecruitForm;
import com.lftall.clan.RecruitDtos.RecruitListItem;
import com.lftall.clan.RecruitRepository.ListFilter;
import com.lftall.clan.RecruitRepository.RecruitData;
import com.lftall.clan.RecruitRepository.RecruitRow;
import com.lftall.common.Codes.Game;
import com.lftall.common.Enums;
import com.lftall.common.ListSort;
import com.lftall.common.error.ApiException;
import com.lftall.inbox.RequestEvents;
import com.lftall.site.ViewCounter;

/**
 * 클랜원 모집 글 (2026-10-12 결정, #23)
 * - 클랜 전체 단위. 인증 클랜의 클랜장 · 운영진만 쓰기 · 수정 · 마감 · 삭제 (403 NOT_CLAN_STAFF)
 * - 게시 중(OPEN) 글은 클랜당 1개 (409 RECRUIT_ALREADY_OPEN), 임시저장은 제한 없음
 * - 마감일: closesAt(YYYY-MM-DD)을 글쓴이 시간대로 읽고 그날 끝까지 열림. 오늘~31일 뒤, 상시면 null.
 *   지나면 읽을 때 CLOSED 로 보이고 RecruitCloseJob 이 DB 도 맞춤
 * - 마감된 글은 수정 · 재게시 불가 (409 RECRUIT_CLOSED). 삭제는 숨김(deleted_at) + 대기 가입 신청 CLOSED.
 *   마감해도 대기 신청은 그대로 (48시간 만료)
 * - 게시는 제목 4~40자, 본문 1000자 (#116 전엔 600자), 기타 게임 5개 · 20자. 임시저장은 길이만 검사
 * - 상세는 게시 중인 글만 공개, 그 클랜 클랜장 · 운영진(owner)은 임시저장 · 마감 글도 봄
 * - 가입 신청 (RecruitJoinService): 선수 · 디스코드 연결 필수 (409 DISCORD_NOT_LINKED), 이미 그 클랜 클랜원이면 409 ALREADY_CLAN_MEMBER,
 *   글마다 대기 신청 1개 (409 JOIN_REQUEST_PENDING), interestGames 는 그 클랜 팀 게임 중에서, 한마디 0~150자.
 *   승인 · 거절은 기존 가입 신청 API (ClanJoinService)
 * - 운영자가 대신 올린 글 (#112, ManagedRecruitService): 대신 만든 클랜(managed)에 관리자만 쓰기 · 수정 · 마감 · 삭제 (권한 확인은
 *   admin.ManagedController). 같은 폼 검사 + 원문 링크(선택, https) · 허락 메모(필수, 관리자만). 마감일 기준 시간대 · 이미지는
 *   그 관리자 회원 것. 목록 · 상세에 managed, 상세에 sourceUrl · externalJoinUrl. 사이트 안 가입 신청은 409 EXTERNAL_JOIN_ONLY
 */
@Service
public class RecruitService {

	private final RecruitRepository recruits;
	private final ViewCounter viewCounter;
	private final ClanRepository clans;
	private final ClanManageRepository manage;
	private final RecruitForms forms;
	private final RecruitViews views;
	private final ApplicationEventPublisher events;

	public RecruitService(RecruitRepository recruits, ClanRepository clans, ClanManageRepository manage, RecruitForms forms,
			RecruitViews views, ApplicationEventPublisher events, ViewCounter viewCounter) {
		this.recruits = recruits;
		this.viewCounter = viewCounter;
		this.clans = clans;
		this.manage = manage;
		this.forms = forms;
		this.views = views;
		this.events = events;
	}

	/** GET /api/clans/me/role — 비로그인 · 클랜 없음이면 { role: null } */
	@Transactional(readOnly = true)
	public MyClanRole myRole(AuthSession viewer) {
		if (viewer == null) {
			return new MyClanRole(null);
		}
		return new MyClanRole(recruits.highestRole(viewer.userId()).orElse(null));
	}

	/** GET /api/clans/me/brief — 내가 클랜장 · 운영진인 인증 클랜. 없으면 404 */
	@Transactional(readOnly = true)
	public RecruitClanBrief brief(AuthSession viewer) {
		if (viewer == null) {
			throw ApiException.unauthorized();
		}
		var m = manage.managed(viewer.userId()).orElseThrow(ApiException::notFound);
		ClanRow c = clans.findById(m.clanId()).orElseThrow(ApiException::notFound);
		var teams = views.activeTeams(c.id()).stream()
			.map(t -> new BriefTeam(Game.valueOf(t.game()).label(), t.server(), RecruitViews.league(t), RecruitViews.logo(t.game())))
			.toList();
		return new RecruitClanBrief(c.id().toString(), c.tag(), c.name(), teams);
	}

	/** POST /api/clans/{clanId}/recruits (recruitId = null) · PATCH …/{recruitId} */
	@Transactional
	public String save(String clanId, String recruitId, AuthSession viewer, RecruitForm f) {
		ClanRow clan = staffClan(clanId, viewer);
		RecruitRow before = recruitId == null ? null : views.ownRecruit(clan, recruitId);
		if (before != null && before.status() == RecruitStatus.CLOSED) {
			throw new ApiException(HttpStatus.CONFLICT, "RECRUIT_CLOSED", "마감된 모집 글은 고칠 수 없습니다. 새로 써 주세요");
		}
		RecruitData d = forms.data(f, viewer.userId(), before);
		try {
			if (d.status() == RecruitStatus.OPEN) {
				recruits.closeExpired(clan.id()); // 마감일이 지났는데 아직 정리 안 된 글이 자리를 막지 않게
			}
			if (before == null) {
				return recruits.insert(clan.id(), viewer.userId(), d).toString();
			}
			recruits.update(before.id(), d);
			return before.id().toString();
		}
		catch (DuplicateKeyException e) {
			throw new ApiException(HttpStatus.CONFLICT, "RECRUIT_ALREADY_OPEN",
					"게시 중인 모집 글이 이미 있습니다. 먼저 마감해 주세요");
		}
	}

	/** POST /api/clans/{clanId}/recruits/{recruitId}/close — 게시 중인 글만 */
	@Transactional
	public void close(String clanId, String recruitId, AuthSession viewer) {
		RecruitRow r = views.ownRecruit(staffClan(clanId, viewer), recruitId);
		if (r.status() != RecruitStatus.OPEN) {
			throw new ApiException(HttpStatus.CONFLICT, "RECRUIT_NOT_OPEN", "게시 중인 모집 글만 마감할 수 있습니다");
		}
		recruits.close(r.id());
	}

	/** DELETE /api/clans/{clanId}/recruits/{recruitId} — 숨김 + 대기 가입 신청 CLOSED */
	@Transactional
	public void delete(String clanId, String recruitId, AuthSession viewer) {
		RecruitRow r = views.ownRecruit(staffClan(clanId, viewer), recruitId);
		recruits.delete(r.id());
		events.publishEvent(new RequestEvents.Closed(recruits.closePendingJoins(r.id()), viewer.userId()));
	}

	/** GET /api/clans/{clanId}/recruits?status=ALL|DRAFT|OPEN|CLOSED — 클랜 관리 · 모집 글 탭 */
	@Transactional(readOnly = true)
	public List<MyRecruitRow> mine(String clanId, AuthSession viewer, String status) {
		ClanRow clan = staffClan(clanId, viewer);
		String s = blank(status) || "ALL".equals(status.strip()) ? null : status.strip();
		RecruitStatus filter = Enums.of(RecruitStatus.class, s);
		if (s != null && filter == null) {
			throw invalid("status 는 ALL · DRAFT · OPEN · CLOSED 중 하나입니다");
		}
		return recruits.mine(clan.id()).stream()
			.filter(r -> filter == null || r.status() == filter)
			.map(r -> new MyRecruitRow(r.id().toString(), r.title(), r.status().name(), r.closesOn(), r.joinCount(),
					r.views(), r.at()))
			.toList();
	}

	/** GET /api/recruits?game=&server=&act=&cond=&q= — 게시 중인 글, 최근 게시 순 */
	@Transactional(readOnly = true)
	public List<RecruitListItem> list(String game, String server, String act, String cond, String q, ListSort sort) {
		String g = blank(game) || "all".equals(game) ? null
				: Game.parse(game).orElseThrow(() -> invalid("game 을 확인해 주세요")).name();
		var filter = new ListFilter(g, blank(server) || "all".equals(server) ? null : server.strip(),
				blank(act) || "all".equals(act) ? null : act.strip(),
				blank(cond) || "all".equals(cond) ? null : cond.strip(), blank(q) ? null : q.strip());
		return recruits.list(filter, sort).stream()
			.map(r -> new RecruitListItem(r.id().toString(), r.clanId().toString(), r.tag(), r.name(),
					RecruitViews.labels(r.games()), r.servers(), r.extraGames(), r.title(), r.activities(), r.conditions(),
					r.closesOn(), r.postedAt(), r.managed() ? true : null, r.logoUrl()))
			.toList();
	}

	/** GET /api/recruits/{id} — owner 가 아니면 게시 중인 글만 (아니면 404), 조회수 +1 */
	@Transactional
	public RecruitDetail get(String id, AuthSession viewer) {
		RecruitRow r = recruits.find(uuid(id)).orElseThrow(ApiException::notFound);
		ClanRow c = clans.findById(r.clanId()).orElseThrow(ApiException::notFound);
		boolean owner = viewer != null && c.status() == ClanStatus.APPROVED
				&& clans.roleOf(c.id(), viewer.userId()).filter(x -> x != ClanRole.MEMBER).isPresent();
		boolean live = r.status() == RecruitStatus.OPEN && !r.hidden() && c.status() == ClanStatus.APPROVED;
		if (!owner && !live) {
			throw ApiException.notFound();
		}
		long viewCount = r.views();
		if (viewCounter.count(viewer, owner, () -> recruits.incrementViews(r.id()))) {
			viewCount++;
		}
		boolean pending = viewer != null && recruits.joinPending(r.id(), viewer.userId());
		return views.detail(r, c, viewCount, owner, pending);
	}

	/** 인증 클랜 + 보는 사람이 클랜장 · 운영진 */
	private ClanRow staffClan(String clanId, AuthSession viewer) {
		ClanRow c = clans.findById(uuid(clanId)).orElseThrow(ApiException::notFound);
		if (c.status() != ClanStatus.APPROVED) {
			throw ApiException.notFound();
		}
		if (viewer == null) {
			throw ApiException.unauthorized();
		}
		boolean staff = clans.roleOf(c.id(), viewer.userId()).filter(r -> r != ClanRole.MEMBER).isPresent();
		if (!staff) {
			throw new ApiException(HttpStatus.FORBIDDEN, "NOT_CLAN_STAFF", "클랜장 · 운영진만 할 수 있습니다");
		}
		return c;
	}

}
