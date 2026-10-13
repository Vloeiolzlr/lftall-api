package com.lftall.admin;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.admin.AdminAccountDtos.AuditEntry;
import com.lftall.admin.AdminRepository.Admin;
import com.lftall.admin.AuditLog.Category;
import com.lftall.admin.AuditLog.Entry;
import com.lftall.admin.AuditLog.Tone;
import com.lftall.admin.AuditRepository.Filter;
import com.lftall.admin.AuditRepository.Row;
import com.lftall.common.error.ApiException;

/**
 * 처리 기록 조회 · CSV 내보내기 (SUPER 만, 2026-10-13 결정 #51).
 * - ?range=TODAY|7|30|ALL &kind=ALL|REVIEW|… &actor="운영자 민지" &q= — 모두 선택, 최신순 최대 1000건
 * - range 는 화면의 daysAgo 와 같게 한국 날짜 기준: TODAY = 오늘 0시부터, 7 = 7일 전 0시부터
 * - CSV: 같은 거르기, 최대 10000건, 엑셀용 BOM, 시각은 한국 시간, IP 는 가림. 내보낸 사실도 기록에 한 줄
 */
@Service
public class AuditService {

	static final int LIST_LIMIT = 1000;
	static final int EXPORT_LIMIT = 10_000;
	/** 운영팀 기준 날짜 (오늘 · 7일 · 30일 경계, CSV 시각) */
	static final ZoneId OFFICE = ZoneId.of("Asia/Seoul");
	private static final DateTimeFormatter CSV_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
	private static final Map<String, String> RANGE_LABEL = Map.of("TODAY", "오늘", "7", "7일", "30", "30일", "ALL", "전체");
	private static final Map<String, String> KIND_LABEL = Map.of("ALL", "전체", "REVIEW", "인증 심사", "CONTENT", "숨김 · 마감",
			"SANCTION", "경고 · 정지", "IRREVERSIBLE", "탈퇴 · 삭제", "SITE", "배너 · 공지", "ADMIN", "관리자 계정");

	/** 화면에서 받은 거르기 그대로 (빈칸 = 전체) */
	public record Query(String range, String kind, String actor, String q) {
	}

	private final AuditRepository repo;
	private final AuditLog audit;

	public AuditService(AuditRepository repo, AuditLog audit) {
		this.repo = repo;
		this.audit = audit;
	}

	@Transactional(readOnly = true)
	public List<AuditEntry> list(Query query) {
		return repo.find(filter(query), LIST_LIMIT).stream().map(AuditService::entry).toList();
	}

	/** 대시보드 최근 처리 기록 — adminId 가 있으면 그 관리자 것만 */
	@Transactional(readOnly = true)
	public List<Row> recent(UUID adminId, int limit) {
		return repo.find(new Filter(null, null, null, null, adminId), limit);
	}

	/** UTF-8 CSV (BOM 포함) — 내보낸 사실을 같은 트랜잭션에서 기록 */
	@Transactional
	public byte[] export(Admin me, Query query, String ip) {
		Filter f = filter(query);
		List<Row> rows = repo.find(f, EXPORT_LIMIT);
		var csv = new StringBuilder("﻿");
		csv.append("시각(KST),관리자,처리,대상,메모,접속 IP\r\n");
		for (Row r : rows) {
			csv.append(String.join(",", cell(CSV_TIME.format(r.at().atZone(OFFICE))), cell(r.actor()),
					cell(r.action()), cell(r.target()), cell(r.note()), cell(AdminAccountDtos.maskIp(r.ip()))))
					.append("\r\n");
		}
		String note = "기간 " + RANGE_LABEL.get(norm(query.range(), "ALL")) + " · 종류 "
				+ KIND_LABEL.get(norm(query.kind(), "ALL")) + " · 관리자 " + (f.actor() == null ? "전체" : f.actor())
				+ (f.q() == null ? "" : " · 검색 \"" + f.q() + "\"") + " · " + rows.size() + "건";
		audit.write(me, new Entry("처리 기록 내보내기", Category.ADMIN, Tone.banner, null, null, "처리 기록 CSV", note, null),
				ip);
		return csv.toString().getBytes(StandardCharsets.UTF_8);
	}

	// ─────────── 안쪽 ───────────

	private static Filter filter(Query q) {
		String range = norm(q.range(), "ALL");
		Instant from = switch (range) {
			case "ALL" -> null;
			case "TODAY" -> dayStart(0);
			case "7" -> dayStart(7);
			case "30" -> dayStart(30);
			default -> throw invalid("range 는 TODAY · 7 · 30 · ALL 중 하나입니다");
		};
		String kind = norm(q.kind(), "ALL");
		if (!KIND_LABEL.containsKey(kind)) {
			throw invalid("kind 는 ALL · REVIEW · CONTENT · SANCTION · IRREVERSIBLE · SITE · ADMIN 중 하나입니다");
		}
		String actor = blankToNull(q.actor());
		if ("ALL".equals(actor)) { // 화면의 "전체" 칩
			actor = null;
		}
		String text = blankToNull(q.q());
		if (text != null && text.length() > 100) {
			throw invalid("검색어는 100자까지입니다");
		}
		return new Filter(from, "ALL".equals(kind) ? null : kind, actor, text, null);
	}

	private static Instant dayStart(int daysAgo) {
		return LocalDate.now(OFFICE).minusDays(daysAgo).atStartOfDay(OFFICE).toInstant();
	}

	private static String norm(String v, String fallback) {
		String s = blankToNull(v);
		return s == null ? fallback : s.toUpperCase(Locale.ROOT);
	}

	private static String blankToNull(String v) {
		return v == null || v.isBlank() ? null : v.strip();
	}

	/**
	 * 따옴표로 감싸고, 엑셀이 수식으로 읽을 수 있는 첫 글자(= + - @ 탭 CR)는 앞에 ' 를 붙임 (CSV 수식 주입 막기)
	 */
	static String cell(String v) {
		String s = v == null ? "" : v;
		if (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0) {
			s = "'" + s;
		}
		return "\"" + s.replace("\"", "\"\"") + "\"";
	}

	private static AuditEntry entry(Row r) {
		return new AuditEntry(r.id().toString(), r.at(), r.actor(), r.action(), r.tone(), r.target(), r.note(),
				AdminAccountDtos.maskIp(r.ip()), r.link());
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

}
