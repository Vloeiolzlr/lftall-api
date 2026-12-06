package com.lftall.auth;

import java.time.Instant;
import java.util.UUID;

import org.hibernate.annotations.UuidGenerator;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** 회원 (V2 users). 화면에 안 쓰는 컬럼은 필요해질 때 추가합니다. */
@Entity
@Table(name = "users")
public class User {

	public enum Role { PLAYER, ORG, HOST, ADMIN } // HOST = 대회 주최자 (#142)

	public enum Status { ACTIVE, SUSPENDED, WITHDRAWING, DELETED }

	@Id
	@UuidGenerator(style = UuidGenerator.Style.VERSION_7) // DB 의 uuidv7() 과 같은 형식
	private UUID id;

	@Column(columnDefinition = "citext", nullable = false, unique = true)
	private String email;

	private String passwordHash; // null 이면 구글 · 디스코드로만 로그인

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private Role role;

	@Column(nullable = false)
	private String displayName;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private Status status = Status.ACTIVE;

	private Instant suspendedUntil;

	@Column(nullable = false)
	private boolean suspendPerm;

	@Column(nullable = false)
	private String timezone = "Asia/Seoul";

	/** 알림 · DM · 메일 언어 ko · en (#161) */
	@Column(nullable = false)
	private String locale = "ko";

	@Column(nullable = false)
	private boolean marketingOptIn;

	private Instant termsAgreedAt;

	private Instant lastSeenAt;

	@Column(insertable = false, updatable = false) // DB 기본값 now() · 트리거가 채움
	private Instant createdAt;

	@Column(insertable = false, updatable = false)
	private Instant updatedAt;

	protected User() {
	}

	public User(String email, String passwordHash, Role role, String displayName) {
		this.email = email;
		this.passwordHash = passwordHash;
		this.role = role;
		this.displayName = displayName;
	}

	/** 가입할 때 화면 언어 (#161) — 비었거나 모르는 값은 ko */
	public void useLocale(String locale) {
		this.locale = com.lftall.common.Lang.of(locale).code();
	}

	/** 메일 · 알림 언어 (ko · en) */
	public String getLocale() {
		return locale;
	}

	public void agreeToTerms(Instant at) {
		this.termsAgreedAt = at;
	}

	public void changeRole(Role role) {
		this.role = role;
	}

	public UUID getId() {
		return id;
	}

	public String getEmail() {
		return email;
	}

	public String getPasswordHash() {
		return passwordHash;
	}

	public Role getRole() {
		return role;
	}

	public String getDisplayName() {
		return displayName;
	}

	public Status getStatus() {
		return status;
	}

	public Instant getSuspendedUntil() {
		return suspendedUntil;
	}

	public boolean isSuspendPerm() {
		return suspendPerm;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

}
