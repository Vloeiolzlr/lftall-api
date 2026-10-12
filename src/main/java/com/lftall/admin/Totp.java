package com.lftall.admin;

import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.OptionalLong;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 2단계 인증 (2026-10-12 결정, #37) — 구글 OTP · Authy 같은 인증 앱 표준 TOTP (RFC 6238, 6자리 · 30초 · HMAC-SHA1).
 * - 앞뒤 한 칸(30초)까지 인정. 몇 번째 칸에서 맞았는지 돌려줘서 한 번 쓴 코드를 다시 못 쓰게 함
 * - 비밀 키는 AES-256-GCM 으로 암호화한 값만 DB 에 저장 (키 = SHA-256(ADMIN_TOTP_KEY))
 * 라이브러리 없이 JDK 만 씀.
 */
@Component
public class Totp {

	private static final int DIGITS = 6;
	private static final long PERIOD = 30;
	private static final String BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
	private static final SecureRandom RANDOM = new SecureRandom();

	private final SecretKeySpec key;

	public Totp(@Value("${lftall.admin.totp-key:}") String totpKey) {
		String k = totpKey.isBlank() ? "lftall-local-totp-key" : totpKey;
		try {
			this.key = new SecretKeySpec(MessageDigest.getInstance("SHA-256").digest(k.getBytes(StandardCharsets.UTF_8)),
					"AES");
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	// ─────────── 비밀 키 ───────────

	/** 새 비밀 키 (160비트, Base32 32글자) — 인증 앱에 등록하는 값 */
	public static String newSecret() {
		byte[] b = new byte[20];
		RANDOM.nextBytes(b);
		return base32(b);
	}

	/** 인증 앱 QR 내용. 앱에는 "LFTALL (이메일)" 로 보임 */
	public static String otpauthUrl(String secret, String email) {
		String label = enc("LFTALL:" + email);
		return "otpauth://totp/" + label + "?secret=" + secret + "&issuer=LFTALL&algorithm=SHA1&digits=" + DIGITS
				+ "&period=" + PERIOD;
	}

	public String encrypt(String secret) {
		try {
			byte[] iv = new byte[12];
			RANDOM.nextBytes(iv);
			Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
			c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
			byte[] ct = c.doFinal(secret.getBytes(StandardCharsets.US_ASCII));
			return "v1:" + Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + ct.length).put(iv).put(ct).array());
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	/** ADMIN_TOTP_KEY 가 바뀌었으면 풀 수 없음 → IllegalStateException */
	public String decrypt(String stored) {
		try {
			byte[] all = Base64.getDecoder().decode(stored.substring(3));
			Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
			c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, all, 0, 12));
			return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.US_ASCII);
		}
		catch (GeneralSecurityException | RuntimeException e) {
			throw new IllegalStateException("2단계 인증 키를 풀 수 없습니다 (ADMIN_TOTP_KEY 확인)", e);
		}
	}

	// ─────────── 코드 ───────────

	/** 지금 30초 칸 번호 */
	public static long step(Instant now) {
		return now.getEpochSecond() / PERIOD;
	}

	/** 맞으면 맞은 칸 번호. 앞뒤 한 칸까지, afterStep 이하 칸(이미 쓴 코드)은 안 봄 */
	public static OptionalLong verify(String secret, String code, Instant now, Long afterStep) {
		if (code == null || !code.matches("\\d{" + DIGITS + "}")) {
			return OptionalLong.empty();
		}
		long current = step(now);
		for (long s = current - 1; s <= current + 1; s++) {
			if (afterStep != null && s <= afterStep) {
				continue;
			}
			if (MessageDigest.isEqual(code(secret, s).getBytes(StandardCharsets.US_ASCII),
					code.getBytes(StandardCharsets.US_ASCII))) {
				return OptionalLong.of(s);
			}
		}
		return OptionalLong.empty();
	}

	/** 칸 번호 → 6자리 코드 (RFC 4226 HOTP). 테스트도 이걸로 코드를 만듦 */
	public static String code(String secret, long step) {
		try {
			Mac mac = Mac.getInstance("HmacSHA1");
			mac.init(new SecretKeySpec(unbase32(secret), "HmacSHA1"));
			byte[] h = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
			int o = h[h.length - 1] & 0x0f;
			int bin = ((h[o] & 0x7f) << 24) | ((h[o + 1] & 0xff) << 16) | ((h[o + 2] & 0xff) << 8) | (h[o + 3] & 0xff);
			return String.format("%06d", bin % 1_000_000);
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	// ─────────── Base32 (RFC 4648, 패딩 없음) ───────────

	static String base32(byte[] data) {
		var sb = new StringBuilder();
		int buf = 0;
		int bits = 0;
		for (byte b : data) {
			buf = (buf << 8) | (b & 0xff);
			bits += 8;
			while (bits >= 5) {
				sb.append(BASE32.charAt((buf >> (bits - 5)) & 31));
				bits -= 5;
			}
		}
		if (bits > 0) {
			sb.append(BASE32.charAt((buf << (5 - bits)) & 31));
		}
		return sb.toString();
	}

	static byte[] unbase32(String s) {
		var out = new java.io.ByteArrayOutputStream();
		int buf = 0;
		int bits = 0;
		for (char ch : s.toUpperCase().toCharArray()) {
			int v = BASE32.indexOf(ch);
			if (v < 0) {
				continue; // 공백 · '=' 무시
			}
			buf = (buf << 5) | v;
			bits += 5;
			if (bits >= 8) {
				out.write((buf >> (bits - 8)) & 0xff);
				bits -= 8;
			}
		}
		return out.toByteArray();
	}

	private static String enc(String s) {
		return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
	}

}
