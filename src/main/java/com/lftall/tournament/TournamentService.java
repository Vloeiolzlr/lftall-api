package com.lftall.tournament;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.auth.User;
import com.lftall.common.Codes.Game;
import com.lftall.common.ListSort;
import com.lftall.common.error.ApiException;
import com.lftall.common.text.RichText;
import com.lftall.posting.PostingDtos.Page;
import com.lftall.tournament.TournamentDtos.Created;
import com.lftall.tournament.TournamentDtos.MyTournament;
import com.lftall.tournament.TournamentDtos.TournamentCard;
import com.lftall.tournament.TournamentDtos.TournamentDetail;
import com.lftall.tournament.TournamentDtos.TournamentForm;
import com.lftall.tournament.TournamentRepository.Fields;
import com.lftall.tournament.TournamentRepository.Row;
import com.lftall.upload.FileStorage;
import com.lftall.site.AdminIps;

/**
 * 대회 게시판 등록 · 수정 · 취소 (#146, 2026-12-02 결정).
 * - 로그인한 회원 누구나 (선수 · 구단 · 주최자 · 관리자). 주최자 계정 글은 HOST(배지 없음), 나머지는 REPORT(회원 등록)
 * - 회원은 승인 대기로 등록, 관리자가 올리면 바로 승인. 회원 1명당 하루(24시간) 10건
 * - 승인 뒤 수정은 바로 반영 + 관리자 "수정됨"(edited_at). 원문 · 신청 링크가 바뀌면 다시 승인 대기
 * - 반려된 글을 고치면 다시 승인 대기
 * - 본인 삭제는 없고 "대회 취소" 표시만 (삭제는 관리자)
 * - 공개 목록 · 상세는 승인 · 안 숨긴 글만. 승인 전 · 반려 · 숨김 글은 등록자 · 관리자만 (그 외 404)
 * - 이미지 0~3장 순서대로, 첫 장이 목록 대표. 상금 · 참가 조건은 편집기 서식 (#148)
 * - 관리자는 제보(tipId)로 글을 쓸 수 있음. 관리자 글은 원문 링크가 같은 공개 글이 있으면 409 DUPLICATE_SOURCE (#150)
 * - 주최(필수) · 주관 · 후원(선택) 따로. 주최자 계정 글은 상세에 올린 사람 이름(posterName)도 (#165)
 */
@Service
public class TournamentService {

	public static final int DAILY_MAX = 10;
	static final int TITLE_MAX = 100;
	static final int GAME_NAME_MAX = 30;
	static final int HOST_MAX = 50;
	static final int ORGANIZER_MAX = 50;
	static final int SPONSOR_MAX = 100;
	static final int URL_MAX = 500;
	static final int PRIZE_MAX = 300;
	static final int CONDITIONS_MAX = 300;
	static final int IMAGES_MAX = 3;
	static final int BODY_MAX = 5000;

	private final TournamentRepository repo;
	private final FileStorage storage;
	private final ApplicationEventPublisher events;
	private final TournamentTipService tips;
	private final AdminIps adminIps;

	public TournamentService(TournamentRepository repo, FileStorage storage, ApplicationEventPublisher events,
			TournamentTipService tips, AdminIps adminIps) {
		this.adminIps = adminIps;
		this.repo = repo;
		this.storage = storage;
		this.events = events;
		this.tips = tips;
	}

	// ─────────── 읽기 ───────────

	public static final int PAGE_SIZE = 20;
	static final int PAGE_SIZE_MAX = 50;

	/** 공개 목록 — badge(HOST · REPORT) · game(OW2 · VAL · LOL · ETC) 은 null 이면 전체, excludeClosed = 마감 제외 */
	@Transactional(readOnly = true)
	public Page<TournamentCard> list(String badge, String game, boolean excludeClosed, ListSort sort, Integer page,
			Integer size) {
		String b = badge == null || badge.isBlank() ? null : badge(badge);
		String g = game == null || game.isBlank() ? null : game(game);
		int p = page == null ? 0 : Math.max(page, 0);
		int n = size == null ? PAGE_SIZE : Math.min(Math.max(size, 1), PAGE_SIZE_MAX);
		Instant now = Instant.now();
		List<TournamentCard> content = repo.list(b, g, excludeClosed, sort, p * n, n).stream()
			.map(t -> card(t, now))
			.toList();
		return new Page<>(content, p, n, repo.count(b, g, excludeClosed));
	}

	/** 상세 — 공개 글은 누구나, 아니면 등록자 · 관리자만. 공개 글을 등록자 말고 다른 사람이 열면 조회수 +1 */
	@Transactional
	public TournamentDetail get(String id, AuthSession me) {
		Row t = repo.find(uuid(id)).orElseThrow(ApiException::notFound);
		boolean owner = me != null && t.userId().equals(me.userId());
		boolean admin = me != null && me.role() == User.Role.ADMIN;
		if (!t.visible() && !owner && !admin) {
			throw ApiException.notFound();
		}
		if (t.visible() && !owner && !adminIps.skip(me)) { // 관리자 계정 · IP 는 안 셈 (#195)
			repo.addView(t.id());
		}
		boolean extra = owner || admin;
		return new TournamentDetail(t.id().toString(), t.badge(), t.title(), t.game(), t.gameName(), t.hostName(),
				t.sourceUrl(), t.signupUrl(), t.signupEndsAt(), t.startsAt(), t.endsAt(), t.prize(), t.conditions(),
				t.body(), t.cover(), t.images(), t.closed(Instant.now()), t.canceledAt() != null, t.createdAt(),
				t.updatedAt(), extra ? t.status() : null, extra ? t.rejectReason() : null,
				extra ? t.hiddenAt() != null : null, owner ? true : null, t.organizerName(), t.sponsorName(),
				"HOST".equals(t.badge()) ? repo.posterName(t.userId()).orElse(null) : null);
	}

	/** 내가 올린 글 전부 (승인 대기 · 반려 · 숨김 포함) */
	@Transactional(readOnly = true)
	public List<MyTournament> mine(AuthSession me) {
		requireLogin(me);
		Instant now = Instant.now();
		return repo.mine(me.userId()).stream()
			.map(t -> new MyTournament(t.id().toString(), t.badge(), t.title(), t.game(), t.gameName(),
					t.signupEndsAt(), t.status(), t.rejectReason(), t.hiddenAt() != null, t.closed(now),
					t.canceledAt() != null, t.createdAt()))
			.toList();
	}

	static TournamentCard card(Row t, Instant now) {
		return new TournamentCard(t.id().toString(), t.badge(), t.title(), t.game(), t.gameName(), t.hostName(),
				t.signupEndsAt(), t.startsAt(), t.endsAt(), plainOrNull(t.prize()), t.cover(), t.images(), t.closed(now),
				t.canceledAt() != null, t.createdAt());
	}

	// ─────────── 등록 · 수정 · 취소 ───────────

	@Transactional
	public Created create(AuthSession me, TournamentForm f) {
		requireLogin(me);
		boolean admin = me.role() == User.Role.ADMIN;
		Fields v = validate(f, null, me.userId());
		var tip = f.tipId() == null || f.tipId().isBlank() ? null : tipOf(f.tipId(), admin);
		if (admin) {
			rejectDuplicate(v.sourceUrl(), null);
		}
		if (!admin && repo.countSince(me.userId(), Instant.now().minus(Duration.ofDays(1))) >= DAILY_MAX) {
			throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_TOURNAMENTS",
					"대회는 하루에 " + DAILY_MAX + "건까지 올릴 수 있습니다");
		}
		String badge = me.role() == User.Role.HOST ? "HOST" : "REPORT";
		UUID id = repo.insert(me.userId(), badge, v, admin);
		if (tip != null) {
			tips.used(tip, id, v.title(), me.userId());
		}
		if (!admin) {
			events.publishEvent(new TournamentEvents.NeedsReview(
					repo.adminUserIds(), v.title(), "새 대회 글", me.userId()));
		}
		return new Created(id.toString());
	}

	@Transactional
	public void update(String id, AuthSession me, TournamentForm f) {
		Row t = own(id, me);
		Fields v = validate(f, t, me.userId());
		String status = t.status();
		Instant editedAt = t.editedAt();
		if (me.role() != User.Role.ADMIN) {
			boolean linksChanged = !v.sourceUrl().equals(t.sourceUrl())
					|| !Objects.equals(v.signupUrl(), t.signupUrl());
			String what = null;
			if ("REJECTED".equals(status) || ("APPROVED".equals(status) && linksChanged)) {
				what = "REJECTED".equals(status) ? "다시 제출된 대회 글" : "링크가 바뀐 대회 글 (다시 승인 대기)";
				status = "PENDING";
				editedAt = null;
			}
			else if ("APPROVED".equals(status) && changed(v, t)) {
				what = t.editedAt() == null ? "승인 뒤 수정된 대회 글" : null; // 확인 전 여러 번 고치면 첫 번만
				editedAt = Instant.now();
			}
			if (what != null) {
				events.publishEvent(new TournamentEvents.NeedsReview(
						repo.adminUserIds(), v.title(), what, me.userId()));
			}
		}
		repo.update(t.id(), v, status, editedAt);
	}

	@Transactional
	public void cancel(String id, AuthSession me) {
		repo.cancel(own(id, me).id());
	}

	// ─────────── 검사 ───────────

	/** 제보로 글 쓰기 — 관리자만 (회원이 보내면 400), 열린 제보만 (409 TIP_NOT_OPEN) */
	private TournamentTipRepository.Tip tipOf(String tipId, boolean admin) {
		if (!admin) {
			throw invalid("공유된 대회로 글 쓰기(tipId)는 관리자만 할 수 있습니다");
		}
		return tips.lockOpen(uuid(tipId));
	}

	/** 원문 링크가 같은 공개 글이 있으면 409 DUPLICATE_SOURCE (승인 · 관리자 등록) */
	void rejectDuplicate(String sourceUrl, UUID exceptId) {
		repo.publicWithSource(sourceUrl, exceptId).ifPresent(d -> {
			throw new ApiException(HttpStatus.CONFLICT, "DUPLICATE_SOURCE",
					"같은 원문 링크로 이미 공개된 대회 글이 있습니다: 「" + d.title() + "」");
		});
	}

	/** 등록자 본인 글만 (남의 글 · 없는 글은 404) */
	Row own(String id, AuthSession me) {
		requireLogin(me);
		return repo.find(uuid(id))
			.filter(t -> t.userId().equals(me.userId()))
			.orElseThrow(ApiException::notFound);
	}

	/** 요청 값 검사 · 정리. current = 수정 중인 글 (등록이면 null) */
	private Fields validate(TournamentForm f, Row current, UUID userId) {
		if (f == null) {
			throw invalid("대회 정보를 보내 주세요");
		}
		String title = required(f.title(), TITLE_MAX, "제목(title)");
		String game = game(f.game());
		String gameName = "ETC".equals(game) ? required(f.gameName(), GAME_NAME_MAX, "게임 이름(gameName)") : null;
		String hostName = required(f.hostName(), HOST_MAX, "주최(hostName)");
		String organizerName = optional(f.organizerName(), ORGANIZER_MAX, "주관(organizerName)");
		String sponsorName = optional(f.sponsorName(), SPONSOR_MAX, "후원(sponsorName)");
		String sourceUrl = https(f.sourceUrl(), "원문 링크(sourceUrl)");
		if (sourceUrl == null) {
			throw invalid("원문 링크(sourceUrl)를 넣어 주세요");
		}
		String signupUrl = https(f.signupUrl(), "참가 신청 링크(signupUrl)");
		if (f.signupEndsAt() == null) {
			throw invalid("신청 마감(signupEndsAt)을 넣어 주세요");
		}
		boolean deadlineChanged = current == null || !f.signupEndsAt().equals(current.signupEndsAt());
		if (deadlineChanged && !f.signupEndsAt().isAfter(Instant.now())) {
			throw invalid("신청 마감(signupEndsAt)은 지금 이후여야 합니다");
		}
		if (f.startsAt() != null && f.endsAt() != null && f.endsAt().isBefore(f.startsAt())) {
			throw invalid("대회 종료(endsAt)는 시작(startsAt) 이후여야 합니다");
		}
		String prize = RichText.clean(f.prize(), PRIZE_MAX, "상금 · 보상(prize)");
		String conditions = RichText.clean(f.conditions(), CONDITIONS_MAX, "참가 조건(conditions)");
		String body = RichText.clean(f.body(), BODY_MAX, "본문(body)");
		List<String> images = images(f, current, userId);
		return new Fields(title, game, gameName, hostName, sourceUrl, signupUrl, f.signupEndsAt(), f.startsAt(),
				f.endsAt(), prize, conditions, body == null ? "" : body, images, organizerName, sponsorName);
	}

	/** 승인 뒤 수정에서 뭐라도 바뀌었는지 (링크는 따로 봄) */
	private static boolean changed(Fields v, Row t) {
		return !v.title().equals(t.title()) || !v.game().equals(t.game())
				|| !Objects.equals(v.gameName(), t.gameName()) || !v.hostName().equals(t.hostName())
				|| !v.signupEndsAt().equals(t.signupEndsAt()) || !Objects.equals(v.startsAt(), t.startsAt())
				|| !Objects.equals(v.endsAt(), t.endsAt()) || !Objects.equals(v.prize(), t.prize())
				|| !Objects.equals(v.conditions(), t.conditions()) || !v.body().equals(t.body())
				|| !v.images().equals(t.images()) || !Objects.equals(v.organizerName(), t.organizerName())
				|| !Objects.equals(v.sponsorName(), t.sponsorName());
	}

	/** OW2 · VAL · LOL (표시값도 받음) 또는 ETC · 기타 */
	static String game(String value) {
		if (value != null && ("ETC".equalsIgnoreCase(value.strip()) || "기타".equals(value.strip()))) {
			return "ETC";
		}
		return Game.parse(value)
			.map(Game::name)
			.orElseThrow(() -> invalid("게임(game)은 OW2 · VAL · LOL · ETC 중 하나입니다"));
	}

	/** 목록 필터 배지: HOST(배지 없음) · REPORT(회원 등록) */
	static String badge(String value) {
		return switch (value.strip().toUpperCase()) {
			case "HOST" -> "HOST";
			case "REPORT" -> "REPORT";
			default -> throw invalid("배지(badge)는 HOST · REPORT 중 하나입니다");
		};
	}

	/** https 주소만, 500자까지. 빈 값은 null */
	static String https(String value, String label) {
		if (value == null || value.isBlank()) {
			return null;
		}
		String u = value.strip();
		if (u.length() > URL_MAX) {
			throw invalid(label + "는 " + URL_MAX + "자까지입니다");
		}
		try {
			URI uri = new URI(u);
			if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getHost().isBlank()) {
				throw invalid(label + "는 https:// 로 시작하는 주소여야 합니다");
			}
		}
		catch (java.net.URISyntaxException e) {
			throw invalid(label + " 주소 모양이 올바르지 않습니다");
		}
		return u;
	}

	/**
	 * 이미지 0~3장 (순서 그대로, 같은 주소는 한 번만). images 가 없으면 옛 웹 화면의 posterUrl 한 장.
	 * 글에 이미 있던 이미지는 그대로, 새로 넣은 것만 직접 올린 TOURNAMENT_POSTER 인지 확인
	 */
	private List<String> images(TournamentForm f, Row current, UUID userId) {
		List<String> in = f.images() != null ? f.images()
				: f.posterUrl() == null || f.posterUrl().isBlank() ? List.of() : List.of(f.posterUrl());
		if (in.size() > IMAGES_MAX) {
			throw invalid("이미지(images)는 " + IMAGES_MAX + "장까지입니다");
		}
		var kept = new HashSet<String>(current == null ? List.of() : current.images());
		var out = new ArrayList<String>();
		for (String url : in) {
			if (url == null || url.isBlank()) {
				throw invalid("이미지 주소(images)를 확인해 주세요");
			}
			String u = url.strip();
			if (out.contains(u)) {
				continue;
			}
			if (!kept.contains(u)) {
				ownUpload(u, userId);
			}
			out.add(u);
		}
		return List.copyOf(out);
	}

	/** 직접 올린 TOURNAMENT_POSTER 공개 파일만 */
	private void ownUpload(String u, UUID userId) {
		String prefix = storage.publicUrl("");
		if (u.length() > URL_MAX || !u.startsWith(prefix)
				|| !repo.ownsPublicUpload(userId, u.substring(prefix.length()))) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_UPLOAD", "직접 올린 이미지만 쓸 수 있습니다");
		}
	}

	/** 목록 카드용 서식 뺀 글 (없으면 null) */
	static String plainOrNull(String v) {
		String t = RichText.text(v);
		return t.isBlank() ? null : t;
	}

	private static String required(String value, int max, String label) {
		String s = value == null ? "" : value.strip();
		if (s.isEmpty() || s.length() > max) {
			throw invalid(label + "은(는) 1~" + max + "자입니다");
		}
		return s;
	}

	/** 빈 값은 null, 있으면 max 자까지 */
	private static String optional(String value, int max, String label) {
		String s = value == null ? "" : value.strip();
		if (s.length() > max) {
			throw invalid(label + "은(는) " + max + "자까지입니다");
		}
		return s.isEmpty() ? null : s;
	}

	static void requireLogin(AuthSession me) {
		if (me == null) {
			throw ApiException.unauthorized();
		}
	}

	static UUID uuid(String id) {
		try {
			return UUID.fromString(id);
		}
		catch (IllegalArgumentException | NullPointerException e) {
			throw ApiException.notFound();
		}
	}

	static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

}
