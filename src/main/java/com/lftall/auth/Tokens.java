package com.lftall.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 비밀 토큰 (#227) — 세션 · 비밀번호 재설정 · 소셜 가입 대기 · 관리자 로그인 2단계 · 관리자 초대가 같이 씀.
 * DB 에는 토큰 대신 SHA-256 해시만 저장 (DB 가 새도 토큰으로 못 씀)
 */
public final class Tokens {

	private static final SecureRandom RANDOM = new SecureRandom();

	private Tokens() {
	}

	/** 256비트 무작위 → URL 에 써도 되는 Base64 (43자) */
	public static String newToken() {
		byte[] bytes = new byte[32];
		RANDOM.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	/** SHA-256 해시 (bytea 칸용) */
	public static byte[] hash(String token) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	/** SHA-256 해시를 16진수 글자로 (text 칸용) */
	public static String hashHex(String token) {
		return HexFormat.of().formatHex(hash(token));
	}

}
