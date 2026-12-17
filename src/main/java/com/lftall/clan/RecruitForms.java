package com.lftall.clan;

import static com.lftall.common.Texts.blank;
import static com.lftall.common.error.ApiException.invalid;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.lftall.clan.RecruitDtos.RecruitForm;
import com.lftall.clan.RecruitDtos.RecruitImage;
import com.lftall.clan.RecruitRepository.RecruitData;
import com.lftall.clan.RecruitRepository.RecruitRow;
import com.lftall.common.Enums;
import com.lftall.common.error.ApiException;
import com.lftall.common.text.RichText;
import com.lftall.upload.FileStorage;

import tools.jackson.databind.json.JsonMapper;

/**
 * 클랜원 모집 글 폼 검사 · 정리 (#23) — 클랜장 · 운영진 글과 운영자가 대신 올린 글 (#112) 이 같이 씀.
 * 게시는 제목 4~40자, 본문 1000자, 기타 게임 5개 · 20자, 사진 0~5장 (#114). 임시저장은 길이만 검사.
 * 마감일: 글쓴이 시간대로 그날 끝까지, 오늘~31일 뒤
 */
@Component
class RecruitForms {

	static final List<String> ACTIVITIES = List.of("내전", "클랜대전", "스크림", "대회", "친목");
	static final List<String> CONDITIONS = List.of("voice", "adult", "twice");
	private static final int TITLE_MIN = 4;
	private static final int TITLE_MAX = 40;
	private static final int BODY_MAX = 1000;
	private static final int EXTRA_GAMES_MAX = 5;
	private static final int EXTRA_GAME_LENGTH = 20;
	private static final int CLOSES_MAX_DAYS = 31;
	private static final int IMAGES_MAX = 5;
	private static final int IMAGE_URL_MAX = 500;

	private final RecruitRepository recruits;
	private final RecruitViews views;
	private final FileStorage storage;
	private final JsonMapper json;

	RecruitForms(RecruitRepository recruits, RecruitViews views, FileStorage storage, JsonMapper json) {
		this.recruits = recruits;
		this.views = views;
		this.storage = storage;
		this.json = json;
	}

	/** 폼 검사 · 정리. userId = 글쓴이 (마감일 시간대 · 이미지 주인) */
	RecruitData data(RecruitForm f, UUID userId, RecruitRow before) {
		if (f == null) {
			throw invalid("모집 글 내용을 보내 주세요");
		}
		RecruitStatus status = Enums.of(RecruitStatus.class, f.status() == null ? "" : f.status().strip());
		if (status != RecruitStatus.DRAFT && status != RecruitStatus.OPEN) {
			throw invalid("status 는 DRAFT · OPEN 중 하나입니다");
		}
		boolean open = status == RecruitStatus.OPEN;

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
			views.images(before.imagesJson()).forEach(i -> kept.add(i.url()));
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

}
