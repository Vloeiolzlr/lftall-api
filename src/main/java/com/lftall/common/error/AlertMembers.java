package com.lftall.common.error;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 에러 알림에 붙일 회원 이름 (#ISSUE). "닉네임 (선수)" 처럼 이름 + 역할만 — 이메일 · 연락처는 절대 안 씀.
 * 이름: 구단 이름 → 선수 닉네임 → 가입 때 이름 (관리자 회원 목록과 같은 순서)
 * 알림 스레드에서만 부르고, 못 찾거나 DB 가 안 되면 null (알림은 회원 id 만 붙여서 보냄)
 */
@Component
public class AlertMembers {

	private final JdbcTemplate jdbc;

	public AlertMembers(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public String label(UUID userId) {
		try {
			List<String> rows = jdbc.query("""
					SELECT u.role, COALESCE(o.name, p.nickname::text, u.display_name) AS name
					  FROM users u
					  LEFT JOIN player_profiles p ON p.user_id = u.id
					  LEFT JOIN orgs o ON o.owner_user_id = u.id
					 WHERE u.id = ?
					""", (rs, i) -> label(rs.getString("name"), rs.getString("role")), userId);
			return rows.isEmpty() ? null : rows.getFirst();
		}
		catch (RuntimeException e) {
			return null;
		}
	}

	/** ("또치", PLAYER) → "또치 (선수)". 이름이 없으면 역할만 */
	static String label(String name, String role) {
		String r = switch (role == null ? "" : role) {
			case "PLAYER" -> "선수";
			case "ORG" -> "구단";
			case "HOST" -> "주최자";
			case "ADMIN" -> "운영자";
			default -> role;
		};
		if (name == null || name.isBlank()) {
			return r;
		}
		return ErrorAlerter.clean(name, 40) + (r == null || r.isEmpty() ? "" : " (" + r + ")");
	}

}
