package com.lftall.clan;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.auth.User;
import com.lftall.clan.ClanDtos.Record;
import com.lftall.clan.ClanRepository.ClanRow;
import com.lftall.clan.ClanRepository.TeamRow;
import com.lftall.clan.RecruitDtos.BriefTeam;
import com.lftall.clan.RecruitDtos.DetailTeam;
import com.lftall.clan.RecruitDtos.ManagedRecruit;
import com.lftall.clan.RecruitDtos.MyClanRole;
import com.lftall.clan.RecruitDtos.MyRecruitRow;
import com.lftall.clan.RecruitDtos.RecruitClanBrief;
import com.lftall.clan.RecruitDtos.RecruitDetail;
import com.lftall.clan.RecruitDtos.RecruitForm;
import com.lftall.clan.RecruitDtos.RecruitImage;
import com.lftall.clan.RecruitDtos.RecruitJoinForm;
import com.lftall.clan.RecruitDtos.RecruitListItem;
import com.lftall.clan.RecruitRepository.ListFilter;
import com.lftall.clan.RecruitRepository.RecruitData;
import com.lftall.clan.RecruitRepository.RecruitRow;
import com.lftall.common.Codes.Game;
import com.lftall.common.ListSort;
import com.lftall.common.error.ApiException;
import com.lftall.common.text.RichText;
import com.lftall.inbox.RequestEvents;
import com.lftall.upload.FileStorage;
import com.lftall.site.AdminIps;

import tools.jackson.databind.json.JsonMapper;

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
 * - 가입 신청: 선수 · 디스코드 연결 필수 (409 DISCORD_NOT_LINKED), 이미 그 클랜 클랜원이면 409 ALREADY_CLAN_MEMBER,
 *   글마다 대기 신청 1개 (409 JOIN_REQUEST_PENDING), interestGames 는 그 클랜 팀 게임 중에서, 한마디 0~150자.
 *   승인 · 거절은 기존 가입 신청 API (ClanJoinService)
 * - 운영자가 대신 올린 글 (#112): 대신 만든 클랜(managed)에 관리자만 쓰기 · 수정 · 마감 · 삭제 (saveManaged 등, 권한 확인은
 *   admin.ManagedController). 같은 폼 검사 + 원문 링크(선택, https) · 허락 메모(필수, 관리자만). 마감일 기준 시간대 · 이미지는
 *   그 관리자 회원 것. 목록 · 상세에 managed, 상세에 sourceUrl · externalJoinUrl. 사이트 안 가입 신청은 409 EXTERNAL_JOIN_ONLY
 */
@Service
public class RecruitService {

	static final List<String> ACTIVITIES = List.of("내전", "클랜대전", "스크림", "대회", "친목");
	static final List<String> CONDITIONS = List.of("voice", "adult", "twice");
	private static final int TITLE_MIN = 4;
	private static final int TITLE_MAX = 40;
	private static final int BODY_MAX = 1000;
	private static final int EXTRA_GAMES_MAX = 5;
	private static final int EXTRA_GAME_LENGTH = 20;
	private static final int MESSAGE_MAX = 150;
	private static final int CLOSES_MAX_DAYS = 31;
	private static final int IMAGES_MAX = 5;
	private static final int IMAGE_URL_MAX = 500;
	private static final String PLACING = "배치 중";
	private static final String MANAGED = "MANAGED";

	private final RecruitRepository recruits;
	private final AdminIps adminIps;
	private final ClanRepository clans;
	private final ClanManageRepository manage;
	private final JoinRequestRepository joins;
	private final FileStorage storage;
	private final ApplicationEventPublisher events;
	private final JsonMapper json;

	public RecruitService(RecruitRepository recruits, ClanRepository clans, ClanManageRepository manage,
			JoinRequestRepository joins, FileStorage storage,
					ApplicationEventPublisher events, JsonMapper json, AdminIps adminIps) {
		this.adminIps = adminIps;
		this.recruits = recruits;
		this.json = json;
		this.events = events;
		this.clans = clans;
		this.manage = manage;
		this.joins = joins;
		this.storage = storage;
	}

	// ─────────── 내 클랜 ───────────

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
		var teams = activeTeams(c.id()).stream()
			.map(t -> new BriefTeam(Game.valueOf(t.game()).label(), t.server(), league(t), logo(t.game())))
			.toList();
		return new RecruitClanBrief(c.id().toString(), c.tag(), c.name(), teams);
	}

	// ─────────── 쓰기 · 수정 · 마감 · 삭제 (클랜장 · 운영진) ───────────

	/** POST /api/clans/{clanId}/recruits (recruitId = null) · PATCH …/{recruitId} */
	@Transactional
	public String save(String clanId, String recruitId, AuthSession viewer, RecruitForm f) {
		ClanRow clan = staffClan(clanId, viewer);
		RecruitRow before = recruitId == null ? null : ownRecruit(clan, recruitId);
		if (before != null && "CLOSED".equals(before.status())) {
			throw new ApiException(HttpStatus.CONFLICT, "RECRUIT_CLOSED", "마감된 모집 글은 고칠 수 없습니다. 새로 써 주세요");
		}
		RecruitData d = data(f, viewer.userId(), before);
		try {
			if ("OPEN".equals(d.status())) {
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
		RecruitRow r = ownRecruit(staffClan(clanId, viewer), recruitId);
		if (!"OPEN".equals(r.status())) {
			throw new ApiException(HttpStatus.CONFLICT, "RECRUIT_NOT_OPEN", "게시 중인 모집 글만 마감할 수 있습니다");
		}
		recruits.close(r.id());
	}

	/** DELETE /api/clans/{clanId}/recruits/{recruitId} — 숨김 + 대기 가입 신청 CLOSED */
	@Transactional
	public void delete(String clanId, String recruitId, AuthSession viewer) {
		RecruitRow r = ownRecruit(staffClan(clanId, viewer), recruitId);
		recruits.delete(r.id());
		events.publishEvent(new RequestEvents.Closed(recruits.closePendingJoins(r.id()), viewer.userId()));
	}

	/** GET /api/clans/{clanId}/recruits?status=ALL|DRAFT|OPEN|CLOSED — 클랜 관리 · 모집 글 탭 */
	@Transactional(readOnly = true)
	public List<MyRecruitRow> mine(String clanId, AuthSession viewer, String status) {
		ClanRow clan = staffClan(clanId, viewer);
		String s = blank(status) || "ALL".equals(status.strip()) ? null : status.strip();
		if (s != null && !Set.of("DRAFT", "OPEN", "CLOSED").contains(s)) {
			throw invalid("status 는 ALL · DRAFT · OPEN · CLOSED 중 하나입니다");
		}
		return recruits.mine(clan.id()).stream()
			.filter(r -> s == null || s.equals(r.status()))
			.map(r -> new MyRecruitRow(r.id().toString(), r.title(), r.status(), r.closesOn(), r.joinCount(),
					r.views(), r.at()))
			.toList();
	}

	// ─────────── 목록 · 상세 ───────────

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
					labels(r.games()), r.servers(), r.extraGames(), r.title(), r.activities(), r.conditions(),
					r.closesOn(), r.postedAt(), r.managed() ? true : null, r.logoUrl()))
			.toList();
	}

	/** GET /api/recruits/{id} — owner 가 아니면 게시 중인 글만 (아니면 404), 조회수 +1 */
	@Transactional
	public RecruitDetail get(String id, AuthSession viewer) {
		RecruitRow r = recruits.find(uuid(id)).orElseThrow(ApiException::notFound);
		ClanRow c = clans.findById(r.clanId()).orElseThrow(ApiException::notFound);
		boolean owner = viewer != null && "APPROVED".equals(c.status())
				&& clans.roleOf(c.id(), viewer.userId()).filter(x -> !"MEMBER".equals(x)).isPresent();
		boolean live = "OPEN".equals(r.status()) && !r.hidden() && "APPROVED".equals(c.status());
		if (!owner && !live) {
			throw ApiException.notFound();
		}
		long views = r.views();
		if (!owner && !adminIps.skip(viewer)) { // 관리자 계정 · IP 는 안 셈 (#195)
			recruits.incrementViews(r.id());
			views++;
		}
		boolean pending = viewer != null && recruits.joinPending(r.id(), viewer.userId());
		return detail(r, c, views, owner, pending);
	}

	/** 상세 응답 — owner(클랜장 · 운영진)면 받은 신청 수도 */
	private RecruitDetail detail(RecruitRow r, ClanRow c, long views, boolean owner, boolean pending) {
		List<TeamRow> teams = activeTeams(c.id());
		var detailTeams = teams.stream()
			.map(t -> new DetailTeam(Game.valueOf(t.game()).label(), t.server(), new Record(t.wins(), t.losses()),
					league(t), logo(t.game())))
			.toList();
		List<RecruitImage> images = images(r.imagesJson());
		RecruitImage first = images.isEmpty() ? null : images.getFirst();
		int founded = c.foundedYear() != null ? c.foundedYear() : c.createdAt().atZone(ZoneOffset.UTC).getYear();
		return new RecruitDetail(r.id().toString(), c.id().toString(), c.tag(), c.name(),
				labels(teams.stream().map(TeamRow::game).toList()),
				teams.stream().map(TeamRow::server).distinct().toList(), r.extraGames(), r.title(), r.activities(),
				r.conditions(), r.closesOn(), r.postedAt() != null ? r.postedAt() : r.createdAt(),
				"APPROVED".equals(c.status()) && !c.managed(), recruits.memberCount(c.id()), String.valueOf(founded),
				detailTeams, r.body(), images, first == null ? null : first.url(),
				first == null ? null : first.width(), first == null ? null : first.height(), views, owner,
				owner ? recruits.joinCount(r.id()) : null, pending, c.managed() ? true : null,
				c.managed() ? r.sourceUrl() : null, c.managed() ? c.externalJoinUrl() : null, c.logoUrl());
	}

	// ─────────── 가입 신청 ───────────

	/** POST /api/recruits/{id}/join — 신청함에 JOIN + recruitId, 받는 쪽에 신청자 디스코드 공개 */
	@Transactional
	public void join(String id, AuthSession viewer, RecruitJoinForm f) {
		if (viewer.role() != User.Role.PLAYER) {
			throw new ApiException(HttpStatus.FORBIDDEN, "NOT_PLAYER", "선수 계정만 쓸 수 있습니다");
		}
		RecruitRow r = recruits.find(uuid(id)).orElseThrow(ApiException::notFound);
		ClanRow c = clans.findById(r.clanId()).orElseThrow(ApiException::notFound);
		if ("DRAFT".equals(r.status()) || r.hidden() || !"APPROVED".equals(c.status())) {
			throw ApiException.notFound();
		}
		if (c.managed()) {
			throw ClanJoinService.externalJoinOnly();
		}
		if ("CLOSED".equals(r.status())) {
			throw new ApiException(HttpStatus.CONFLICT, "RECRUIT_CLOSED", "마감된 모집 글입니다");
		}
		if (f == null) {
			throw invalid("가입 신청 내용을 보내 주세요");
		}
		String message = f.message() == null ? "" : f.message().strip();
		if (message.length() > MESSAGE_MAX) {
			throw invalid("한마디(message)는 " + MESSAGE_MAX + "자까지입니다");
		}
		Set<String> clanGames = new LinkedHashSet<>(activeTeams(c.id()).stream().map(TeamRow::game).toList());
		var interest = new LinkedHashSet<String>();
		for (String g : f.interestGames() == null ? List.<String>of() : f.interestGames()) {
			String code = Game.parse(g).map(Game::name).filter(clanGames::contains)
				.orElseThrow(() -> invalid("관심 게임(interestGames)은 이 클랜 팀 게임 중에서 고르세요"));
			interest.add(code);
		}

		UUID me = viewer.userId();
		if (!joins.discordLinked(me)) {
			throw new ApiException(HttpStatus.CONFLICT, "DISCORD_NOT_LINKED", "디스코드를 연결해야 가입 신청할 수 있습니다");
		}
		if (clans.roleOf(c.id(), me).isPresent()) {
			throw new ApiException(HttpStatus.CONFLICT, "ALREADY_CLAN_MEMBER", "이미 이 클랜의 클랜원입니다");
		}
		var profile = clans.player(me);
		String position = profile.map(ClanRepository.Player::position).orElse("");
		String tier = profile.map(ClanRepository.Player::tier).orElse("");
		try {
			events.publishEvent(new RequestEvents.Received(
					joins.insertRecruit(c.id(), r.id(), me, position, tier, message, List.copyOf(interest)), me));
		}
		catch (DuplicateKeyException e) {
			throw new ApiException(HttpStatus.CONFLICT, "JOIN_REQUEST_PENDING", "이 모집 글에 대기 중인 가입 신청이 있습니다");
		}
	}

	/** DELETE /api/recruits/{id}/join — 승인 전 취소. 대기 신청이 없으면 404 */
	@Transactional
	public void cancelJoin(String id, AuthSession viewer) {
		if (joins.cancelMineForRecruit(uuid(id), viewer.userId()) == 0) {
			throw ApiException.notFound();
		}
	}

	// ─────────── 대신 올린 글 (#112, 관리자만 — 권한 확인은 admin.ManagedController) ───────────

	/**
	 * 대신 만든 클랜에 글 쓰기 (recruitId = null) · 고치기. 같은 폼 검사 + 원문 링크 · 허락 메모.
	 * 대신 만든 클랜이 아니면 404, 게시 중 글이 이미 있으면 409 RECRUIT_ALREADY_OPEN, 마감된 글은 409 RECRUIT_CLOSED
	 */
	@Transactional
	public String saveManaged(UUID clanId, UUID recruitId, RecruitForm f, String sourceUrl, String permissionNote,
			UUID adminUserId) {
		ClanRow clan = recruitId == null
				? clans.findById(clanId).filter(ClanRow::managed).orElseThrow(ApiException::notFound)
				: managedClanOf(recruitId);
		RecruitRow before = recruitId == null ? null : ownRecruit(clan, recruitId.toString());
		if (before != null && "CLOSED".equals(before.status())) {
			throw new ApiException(HttpStatus.CONFLICT, "RECRUIT_CLOSED", "마감된 모집 글은 고칠 수 없습니다. 새로 써 주세요");
		}
		String source = blank(sourceUrl) ? null : sourceUrl.strip();
		if (source != null && (source.length() > 500 || !source.matches("(?i)^https?://\\S+$"))) {
			throw invalid("원문 링크(sourceUrl)는 500자까지의 http(s) 주소여야 합니다");
		}
		String note = blank(permissionNote) ? null : permissionNote.strip();
		if (note == null || note.length() > 500) {
			throw invalid("허락 메모(permissionNote)는 1~500자입니다 (허락받은 곳 · 날짜)");
		}
		RecruitData d = data(f, adminUserId, before);
		UUID id;
		try {
			if ("OPEN".equals(d.status())) {
				recruits.closeExpired(clan.id());
			}
			if (before == null) {
				id = recruits.insert(clan.id(), null, d);
			}
			else {
				recruits.update(before.id(), d);
				id = before.id();
			}
		}
		catch (DuplicateKeyException e) {
			throw new ApiException(HttpStatus.CONFLICT, "RECRUIT_ALREADY_OPEN",
					"게시 중인 모집 글이 이미 있습니다. 먼저 마감해 주세요");
		}
		recruits.setManagedExtra(id, source, note);
		return id.toString();
	}

	/** 관리자 수정 화면 — 상세(숨김 · 마감 · 임시저장도) + 허락 메모. 대신 올린 글이 아니면 404 */
	@Transactional(readOnly = true)
	public ManagedRecruit managedDetail(UUID recruitId) {
		ClanRow c = managedClanOf(recruitId);
		RecruitRow r = ownRecruit(c, recruitId.toString());
		return new ManagedRecruit(detail(r, c, r.views(), false, false), r.permissionNote());
	}

	/** 대신 올린 글 마감 — 게시 중인 글만 (409 RECRUIT_NOT_OPEN). 제목을 돌려줌 (처리 기록용) */
	@Transactional
	public String closeManaged(UUID recruitId) {
		RecruitRow r = ownRecruit(managedClanOf(recruitId), recruitId.toString());
		if (!"OPEN".equals(r.status())) {
			throw new ApiException(HttpStatus.CONFLICT, "RECRUIT_NOT_OPEN", "게시 중인 모집 글만 마감할 수 있습니다");
		}
		recruits.close(r.id());
		return r.title();
	}

	/** 대신 올린 글 삭제 (숨김 처리 — 가입 신청이 없어서 정리할 것도 없음). 제목을 돌려줌 (처리 기록용) */
	@Transactional
	public String deleteManaged(UUID recruitId) {
		RecruitRow r = ownRecruit(managedClanOf(recruitId), recruitId.toString());
		recruits.delete(r.id());
		return r.title();
	}

	/** 대신 올린 글의 클랜 (지운 글 · 일반 클랜 글이면 404) */
	private ClanRow managedClanOf(UUID recruitId) {
		RecruitRow r = recruits.find(recruitId).orElseThrow(ApiException::notFound);
		return clans.findById(r.clanId()).filter(ClanRow::managed).orElseThrow(ApiException::notFound);
	}

	// ─────────── 안쪽 ───────────

	/** 폼 검사 · 정리. userId = 글쓴이 (마감일 시간대 · 이미지 주인) */
	private RecruitData data(RecruitForm f, UUID userId, RecruitRow before) {
		if (f == null) {
			throw invalid("모집 글 내용을 보내 주세요");
		}
		String status = f.status() == null ? "" : f.status().strip();
		if (!"DRAFT".equals(status) && !"OPEN".equals(status)) {
			throw invalid("status 는 DRAFT · OPEN 중 하나입니다");
		}
		boolean open = "OPEN".equals(status);

		String title = f.title() == null ? "" : f.title().strip();
		if (title.length() > TITLE_MAX || (open && title.length() < TITLE_MIN)) {
			throw invalid("제목(title)은 " + TITLE_MIN + "~" + TITLE_MAX + "자입니다");
		}
		// 편집기 HTML 정리 · 보이는 글자 수 (#136). 빈 본문은 예전처럼 ""
		String body = Objects.requireNonNullElse(RichText.clean(f.body(), BODY_MAX, "본문(body)"), "");

		var extra = new LinkedHashSet<String>();
		for (String g : f.extraGames() == null ? List.<String>of() : f.extraGames()) {
			String v = g == null ? "" : g.strip();
			if (v.isEmpty() || v.length() > EXTRA_GAME_LENGTH) {
				throw invalid("기타 게임(extraGames)은 1~" + EXTRA_GAME_LENGTH + "자입니다");
			}
			extra.add(v);
		}
		if (extra.size() > EXTRA_GAMES_MAX) {
			throw invalid("기타 게임(extraGames)은 " + EXTRA_GAMES_MAX + "개까지입니다");
		}
		List<String> activities = pick(f.activities(), ACTIVITIES, "활동(activities)");
		List<String> conditions = pick(f.conditions(), CONDITIONS, "조건(conditions)");

		List<RecruitImage> images = images(f, userId, before);

		// 마감일: 글쓴이 시간대로 그날 끝까지 (다음 날 0시 = closes_at)
		LocalDate closesOn = null;
		String tz = null;
		Instant closesAt = null;
		if (!blank(f.closesAt())) {
			try {
				closesOn = LocalDate.parse(f.closesAt().strip());
			}
			catch (DateTimeException e) {
				throw invalid("마감일(closesAt)은 2026-10-31 형식입니다");
			}
			tz = recruits.userTimezone(userId);
			ZoneId zone = ZoneId.of(tz);
			LocalDate today = LocalDate.now(zone);
			boolean unchanged = before != null && closesOn.equals(before.closesOn());
			if (!unchanged && (closesOn.isBefore(today) || closesOn.isAfter(today.plusDays(CLOSES_MAX_DAYS)))) {
				throw invalid("마감일(closesAt)은 오늘부터 " + CLOSES_MAX_DAYS + "일 뒤까지입니다");
			}
			closesAt = closesOn.plusDays(1).atStartOfDay(zone).toInstant();
		}
		return new RecruitData(title, List.copyOf(extra), activities, conditions, body,
				json.writeValueAsString(images), images.isEmpty() ? null : images.getFirst(), status, closesOn, tz,
				closesAt);
	}

	/**
	 * 사진 0~5장 (#114). 주소 · 원본 가로 · 세로는 같이, 같은 사진 두 번은 안 됨.
	 * 새로 넣은 사진만 "직접 올린 RECRUIT_IMAGE" 인지 확인. images 가 없으면 옛 웹 화면의 imageUrl 한 장
	 */
	private List<RecruitImage> images(RecruitForm f, UUID userId, RecruitRow before) {
		List<RecruitImage> in = f.images() != null ? f.images()
				: blank(f.imageUrl()) ? List.of()
						: List.of(new RecruitImage(f.imageUrl(), f.imageWidth(), f.imageHeight()));
		if (in.size() > IMAGES_MAX) {
			throw invalid("사진(images)은 " + IMAGES_MAX + "장까지입니다");
		}
		Set<String> kept = new HashSet<>();
		if (before != null) {
			images(before.imagesJson()).forEach(i -> kept.add(i.url()));
		}
		String prefix = storage.publicUrl("");
		var out = new ArrayList<RecruitImage>();
		var seen = new HashSet<String>();
		for (RecruitImage i : in) {
			String url = i == null || blank(i.url()) ? null : i.url().strip();
			if (url == null || url.length() > IMAGE_URL_MAX) {
				throw invalid("사진 주소(images.url)를 확인해 주세요");
			}
			if (i.width() == null || i.height() == null || i.width() <= 0 || i.height() <= 0) {
				throw invalid("사진 원본 크기(images.width · images.height)를 보내 주세요");
			}
			if (!seen.add(url)) {
				throw invalid("같은 사진을 두 번 넣을 수 없습니다");
			}
			if (!kept.contains(url)
					&& (!url.startsWith(prefix) || !recruits.ownsUpload(userId, url.substring(prefix.length())))) {
				throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_UPLOAD", "직접 올린 이미지만 쓸 수 있습니다");
			}
			out.add(new RecruitImage(url, i.width(), i.height()));
		}
		return List.copyOf(out);
	}

	private List<RecruitImage> images(String imagesJson) {
		return imagesJson == null ? List.of() : List.of(json.readValue(imagesJson, RecruitImage[].class));
	}

	/** 정해진 값 중에서만 (겹치면 한 번) */
	private static List<String> pick(List<String> values, List<String> allowed, String name) {
		var out = new LinkedHashSet<String>();
		for (String v : values == null ? List.<String>of() : values) {
			if (v == null || !allowed.contains(v.strip())) {
				throw invalid(name + " 은 " + String.join(" · ", allowed) + " 중에서 고르세요");
			}
			out.add(v.strip());
		}
		return List.copyOf(out);
	}

	/** 인증 클랜 + 보는 사람이 클랜장 · 운영진 */
	private ClanRow staffClan(String clanId, AuthSession viewer) {
		ClanRow c = clans.findById(uuid(clanId)).orElseThrow(ApiException::notFound);
		if (!"APPROVED".equals(c.status())) {
			throw ApiException.notFound();
		}
		if (viewer == null) {
			throw ApiException.unauthorized();
		}
		boolean staff = clans.roleOf(c.id(), viewer.userId()).filter(r -> !"MEMBER".equals(r)).isPresent();
		if (!staff) {
			throw new ApiException(HttpStatus.FORBIDDEN, "NOT_CLAN_STAFF", "클랜장 · 운영진만 할 수 있습니다");
		}
		return c;
	}

	/** 이 클랜의 글 (다른 클랜 글 · 지운 글은 404) */
	private RecruitRow ownRecruit(ClanRow clan, String recruitId) {
		RecruitRow r = recruits.find(uuid(recruitId)).orElseThrow(ApiException::notFound);
		if (!r.clanId().equals(clan.id())) {
			throw ApiException.notFound();
		}
		return r;
	}

	/** 운영 중 팀 + 대신 만든 클랜 팀 (#112) */
	private List<TeamRow> activeTeams(UUID clanId) {
		return clans.teams(clanId).stream().filter(t -> "ACTIVE".equals(t.status()) || MANAGED.equals(t.status()))
			.toList();
	}

	private static List<String> labels(List<String> games) {
		var out = new ArrayList<String>();
		for (String g : games) {
			out.add(Game.valueOf(g).label());
		}
		return out;
	}

	/** 리그 — 아직 없으면 "배치 중", 대신 만든 클랜 팀은 null */
	private static String league(TeamRow t) {
		if (MANAGED.equals(t.status())) {
			return null;
		}
		return t.league() == null ? PLACING : t.league();
	}

	/** 게임 로고 — 프론트 public/games 의 파일 (목업과 같은 경로) */
	private static String logo(String game) {
		return switch (Game.valueOf(game)) {
			case OW2 -> "/games/ow2.png";
			case VAL -> "/games/valorant.svg";
			case LOL -> "/games/lol.png";
		};
	}

	private static UUID uuid(String id) {
		try {
			return UUID.fromString(id);
		}
		catch (IllegalArgumentException e) {
			throw ApiException.notFound();
		}
	}

	private static boolean blank(String v) {
		return v == null || v.isBlank();
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

}
