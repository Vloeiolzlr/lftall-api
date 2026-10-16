package com.lftall.site;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 배너 (V6 banners) — 슬롯 hero · band · list, sort_order = 노출 순서 (슬롯 안에서 유일, 트랜잭션 끝에 검사).
 * start_on · end_on 은 한국 날짜 (tz 칸 기본 Asia/Seoul), null = 즉시 / 계속. SQL 은 JdbcTemplate 로 직접
 */
@Repository
public class BannerRepository {

	/** 한 줄. enabled = 노출 켜짐 (프론트 on). mobileImageUrl '' = 없음 (V20) */
	public record Row(UUID id, String slot, int sortOrder, String name, String imageUrl, String mobileImageUrl,
			String alt, String href, boolean newTab, LocalDate startOn, LocalDate endOn, boolean enabled, Instant updatedAt) {
	}

	/** 저장할 값 (아이디 · 순서 빼고) */
	public record Fields(String name, String imageUrl, String mobileImageUrl, String alt, String href, boolean newTab, LocalDate startOn,
			LocalDate endOn, boolean enabled) {
	}

	private static final String COLUMNS = """
			id, slot, sort_order, name, image_url, mobile_image_url, alt, href, new_tab, start_on, end_on, enabled, updated_at""";

	private final JdbcTemplate jdbc;

	public BannerRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 전체 (꺼짐 · 예약 · 종료 포함), 슬롯 · 노출 순서대로 */
	public List<Row> all() {
		return jdbc.query("SELECT " + COLUMNS + " FROM banners ORDER BY slot, sort_order", BannerRepository::row);
	}

	/** 한 슬롯 저장을 한 번에 하나씩 (빈 슬롯에 동시에 추가해도 순서가 꼬이지 않게) — 트랜잭션 끝까지 */
	public void lockSlot(String slot) {
		jdbc.query("SELECT pg_advisory_xact_lock(hashtext(?))", rs -> {
		}, "banners:" + slot);
	}

	public List<Row> inSlot(String slot) {
		return jdbc.query("SELECT " + COLUMNS + " FROM banners WHERE slot = ? ORDER BY sort_order",
				BannerRepository::row, slot);
	}

	/** 이 아이디들 중 다른 슬롯에 있는 것 */
	public List<UUID> inOtherSlot(String slot, Collection<UUID> ids) {
		return jdbc.queryForList("SELECT id FROM banners WHERE slot <> ? AND id = ANY (?::uuid[])", UUID.class, slot,
				(Object) ids.stream().map(UUID::toString).toArray(String[]::new));
	}

	public UUID insert(String slot, int sortOrder, Fields f) {
		return jdbc.queryForObject("""
				INSERT INTO banners (slot, sort_order, name, image_url, mobile_image_url, alt, href, new_tab, start_on,
				                     end_on, enabled)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
				RETURNING id""", UUID.class, slot, sortOrder, f.name(), f.imageUrl(), f.mobileImageUrl(), f.alt(), f.href(), f.newTab(),
				date(f.startOn()), date(f.endOn()), f.enabled());
	}

	/** 바뀐 게 있을 때만 고침 (그래야 updated_at 이 그대로 남음). 고쳤으면 true */
	public boolean update(UUID id, int sortOrder, Fields f) {
		return jdbc.update("""
				UPDATE banners SET sort_order = ?, name = ?, image_url = ?, mobile_image_url = ?, alt = ?, href = ?,
				                   new_tab = ?, start_on = ?, end_on = ?, enabled = ?
				WHERE id = ?
				  AND (sort_order, name, image_url, mobile_image_url, alt, href, new_tab, start_on, end_on, enabled)
				      IS DISTINCT FROM (?, ?, ?, ?, ?, ?, ?, ?::date, ?::date, ?)""",
				sortOrder, f.name(), f.imageUrl(), f.mobileImageUrl(), f.alt(), f.href(), f.newTab(),
				date(f.startOn()), date(f.endOn()), f.enabled(), id,
				sortOrder, f.name(), f.imageUrl(), f.mobileImageUrl(), f.alt(), f.href(), f.newTab(),
				date(f.startOn()), date(f.endOn()), f.enabled()) > 0;
	}

	public void delete(Collection<UUID> ids) {
		if (ids.isEmpty()) {
			return;
		}
		jdbc.update("DELETE FROM banners WHERE id = ANY (?::uuid[])",
				(Object) ids.stream().map(UUID::toString).toArray(String[]::new));
	}

	/** 오늘(한국 날짜) 노출 중 — 켜짐 · 시작일 ≤ 오늘 · 종료일 ≥ 오늘 (종료일 당일까지), 노출 순서대로 */
	public List<Row> live(String slot, LocalDate today) {
		return jdbc.query("SELECT " + COLUMNS + """
				 FROM banners
				WHERE slot = ? AND enabled
				  AND (start_on IS NULL OR start_on <= ?) AND (end_on IS NULL OR end_on >= ?)
				ORDER BY sort_order""", BannerRepository::row, slot, Date.valueOf(today), Date.valueOf(today));
	}

	private static Date date(LocalDate d) {
		return d == null ? null : Date.valueOf(d);
	}

	private static Row row(ResultSet rs, int i) throws SQLException {
		Date start = rs.getDate("start_on");
		Date end = rs.getDate("end_on");
		return new Row(rs.getObject("id", UUID.class), rs.getString("slot"), rs.getInt("sort_order"),
				rs.getString("name"), rs.getString("image_url"), rs.getString("mobile_image_url"), rs.getString("alt"), rs.getString("href"),
				rs.getBoolean("new_tab"), start == null ? null : start.toLocalDate(),
				end == null ? null : end.toLocalDate(), rs.getBoolean("enabled"),
				rs.getTimestamp("updated_at").toInstant());
	}

}
