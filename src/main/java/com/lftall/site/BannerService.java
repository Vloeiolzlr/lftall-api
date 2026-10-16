package com.lftall.site;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.admin.AdminRepository.Admin;
import com.lftall.admin.AuditLog;
import com.lftall.admin.AuditLog.Category;
import com.lftall.admin.AuditLog.Entry;
import com.lftall.admin.AuditLog.Tone;
import com.lftall.common.error.ApiException;
import com.lftall.site.BannerRepository.Fields;
import com.lftall.site.BannerRepository.Row;
import com.lftall.site.SiteDtos.AdminBanner;
import com.lftall.site.SiteDtos.BannerInput;
import com.lftall.site.SiteDtos.PublicBanner;

/**
 * 배너 관리 (2026-10-13 결정, #49). SUPER · OPERATOR 둘 다
 * - 슬롯 저장: 보낸 목록이 슬롯의 전부 (없는 배너는 지움, "new-…" 처럼 없는 아이디는 새로, 배열 순서 = 노출 순서)
 *   개수 제한 hero 6 · band 5 · list 3 (꺼짐 · 종료 포함) → 400 BANNER_LIMIT. 이미지 필수, 링크는 빈칸 · https:// · / 만,
 *   시작일 ≤ 종료일, 다른 슬롯의 배너 아이디 → 400 VALIDATION_FAILED
 * - 모바일 이미지 (7-15-6, #78): 띠 · 목록만, 선택 ("" = 없음). 히어로에 넣으면 400 VALIDATION_FAILED
 * - 노출 판정 "오늘" = 한국 날짜, 종료일 당일까지 노출
 * - 처리 기록 SITE (배너 등록 · 수정 · 삭제 한 건씩, 순서만 바뀌면 "배너 순서 변경" 한 줄), 바로가기 banners
 */
@Service
public class BannerService {

	static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

	/** 슬롯 → [라벨, 최대 개수] (admin-banners.ts BANNER_SLOTS) */
	static final Map<String, Slot> SLOTS = Map.of(
			"hero", new Slot("홈 히어로", 6),
			"band", new Slot("홈 띠 배너", 5),
			"list", new Slot("공고 목록", 3));

	static final List<String> SLOT_ORDER = List.of("hero", "band", "list");

	record Slot(String label, int limit) {
	}

	private final BannerRepository repo;
	private final AuditLog audit;

	public BannerService(BannerRepository repo, AuditLog audit) {
		this.repo = repo;
		this.audit = audit;
	}

	/** GET /api/admin/banners — { hero, band, list } */
	@Transactional(readOnly = true)
	public Map<String, List<AdminBanner>> all() {
		var out = new LinkedHashMap<String, List<AdminBanner>>();
		SLOT_ORDER.forEach(s -> out.put(s, new ArrayList<>()));
		for (Row r : repo.all()) {
			out.get(r.slot()).add(admin(r));
		}
		return out;
	}

	/** GET /api/banners?slot= — 지금 노출 중인 것만 */
	@Transactional(readOnly = true)
	public List<PublicBanner> live(String slot) {
		if (slot == null || !SLOTS.containsKey(slot)) {
			throw invalid("slot 은 hero · band · list 중 하나입니다");
		}
		return repo.live(slot, LocalDate.now(ZONE)).stream()
				.map(r -> new PublicBanner(r.id().toString(), r.imageUrl(), r.mobileImageUrl(), r.alt(), r.href(), r.newTab()))
				.toList();
	}

	/** PUT /api/admin/banners/{slot} */
	@Transactional
	public void save(Admin admin, String slot, List<BannerInput> items, String ip) {
		Slot s = SLOTS.get(slot);
		if (s == null) {
			throw ApiException.notFound();
		}
		if (items.size() > s.limit()) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "BANNER_LIMIT",
					s.label() + " 슬롯은 최대 " + s.limit() + "개까지 등록할 수 있어요");
		}
		var fields = items.stream().map(i -> fields(slot, i)).toList();

		repo.lockSlot(slot);
		Map<UUID, Row> existing = repo.inSlot(slot).stream()
				.collect(Collectors.toMap(Row::id, Function.identity()));
		var ids = new ArrayList<UUID>();
		for (BannerInput item : items) {
			UUID id = uuid(item.bannerId());
			if (id != null && !existing.containsKey(id)) {
				id = null; // 없는 아이디 = 새 배너 (다른 슬롯 것인지는 아래에서)
			}
			ids.add(id);
		}
		var given = items.stream().map(i -> uuid(i.bannerId())).filter(Objects::nonNull).toList();
		if (new HashSet<>(given).size() != given.size() || !repo.inOtherSlot(slot, given).isEmpty()) {
			throw invalid("배너 아이디를 확인해 주세요");
		}

		var entries = new ArrayList<Entry>();
		boolean reordered = false;
		var removed = new ArrayList<>(existing.keySet());
		removed.removeAll(ids);
		for (UUID id : removed) {
			Row r = existing.get(id);
			entries.add(entry("배너 삭제", id, s, r.name(), period(r.startOn(), r.endOn())));
		}
		repo.delete(removed);
		for (int i = 0; i < items.size(); i++) {
			Fields f = fields.get(i);
			UUID id = ids.get(i);
			if (id == null) {
				id = repo.insert(slot, i, f);
				entries.add(entry("배너 등록", id, s, f.name(), note(f)));
				continue;
			}
			Row before = existing.get(id);
			if (!same(before, f)) {
				repo.update(id, i, f);
				entries.add(entry("배너 수정", id, s, f.name(), note(f)));
			}
			else if (before.sortOrder() != i) {
				repo.update(id, i, f);
				reordered = true;
			}
		}
		if (reordered) {
			entries.add(new Entry("배너 순서 변경", Category.SITE, Tone.banner, "BANNER_SLOT", slot, s.label(),
					items.stream().map(BannerService::name).collect(Collectors.joining(" → ")), "banners"));
		}
		entries.forEach(e -> audit.write(admin, e, ip));
	}

	private static AdminBanner admin(Row r) {
		return new AdminBanner(r.id().toString(), r.name(), r.imageUrl(), r.mobileImageUrl(), r.alt(), r.href(), r.newTab(),
				r.startOn() == null ? "" : r.startOn().toString(), r.endOn() == null ? "" : r.endOn().toString(),
				r.enabled(), r.updatedAt());
	}

	private static Fields fields(String slot, BannerInput i) {
		String imageUrl = trim(i.imageUrl());
		if (imageUrl.isEmpty()) {
			throw invalid("배너 이미지를 올려 주세요");
		}
		String mobileImageUrl = trim(i.mobileImageUrl());
		if (slot.equals("hero") && !mobileImageUrl.isEmpty()) {
			throw invalid("히어로 배너는 모바일 이미지를 쓰지 않아요");
		}
		String href = trim(i.href());
		if (!href.isEmpty() && !href.startsWith("https://") && !href.startsWith("/")) {
			throw invalid("링크는 https:// 또는 / 로 시작해야 합니다");
		}
		LocalDate start = date(i.start());
		LocalDate end = date(i.end());
		if (start != null && end != null && start.isAfter(end)) {
			throw invalid("종료일은 시작일과 같거나 뒤여야 합니다");
		}
		return new Fields(name(i), imageUrl, mobileImageUrl, trim(i.alt()), href, i.newTab(), start, end, i.on());
	}

	private static boolean same(Row r, Fields f) {
		return r.name().equals(f.name()) && r.imageUrl().equals(f.imageUrl())
				&& r.mobileImageUrl().equals(f.mobileImageUrl()) && r.alt().equals(f.alt())
				&& r.href().equals(f.href()) && r.newTab() == f.newTab() && Objects.equals(r.startOn(), f.startOn())
				&& Objects.equals(r.endOn(), f.endOn()) && r.enabled() == f.enabled();
	}

	private static Entry entry(String action, UUID id, Slot s, String name, String note) {
		return new Entry(action, Category.SITE, Tone.banner, "BANNER", id.toString(), s.label() + " · " + name, note,
				"banners");
	}

	/** "2026.10.10 → 2026.10.31" (+ " · 모바일 이미지" + " · 노출 끔") */
	private static String note(Fields f) {
		return period(f.startOn(), f.endOn()) + (f.mobileImageUrl().isEmpty() ? "" : " · 모바일 이미지")
				+ (f.enabled() ? "" : " · 노출 끔");
	}

	private static String period(LocalDate start, LocalDate end) {
		return (start == null ? "즉시" : dot(start)) + " → " + (end == null ? "계속" : dot(end));
	}

	private static String dot(LocalDate d) {
		return d.toString().replace('-', '.');
	}

	private static String name(BannerInput i) {
		String n = trim(i.name());
		return n.isEmpty() ? "이름 없음" : n;
	}

	private static LocalDate date(String v) {
		if (v == null || v.isBlank()) {
			return null;
		}
		try {
			return LocalDate.parse(v.strip());
		}
		catch (DateTimeParseException e) {
			throw invalid("날짜를 확인해 주세요");
		}
	}

	private static UUID uuid(String id) {
		try {
			return id == null ? null : UUID.fromString(id);
		}
		catch (IllegalArgumentException e) {
			return null;
		}
	}

	private static String trim(String v) {
		return v == null ? "" : v.strip();
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

}
