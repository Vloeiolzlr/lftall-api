package com.lftall.upload;

import java.util.Set;

/**
 * 업로드 용도 (multipart 의 purpose 값). 용도마다 최대 크기 · 받는 형식 · 비공개 여부가 다릅니다.
 * DB uploads.purpose CHECK 와 이름이 같아야 합니다. BANNER 는 관리자 전용 주소(6단계)에서만 씀.
 */
public enum UploadPurpose {

	AVATAR(5, FileType.IMAGES, false), // 프로필 사진
	HIGHLIGHT(10, FileType.IMAGES, false), // 하이라이트 썸네일
	ORG_LOGO(5, FileType.IMAGES, false), // 구단 로고
	CLAN_LOGO(5, FileType.IMAGES, false), // 클랜 로고 (#118)
	VERIFY_DOC(10, FileType.DOCS, true), // 구단 인증 서류 — 비공개, 관리자만
	POSTING_IMAGE(10, FileType.IMAGES, false), // 공고 이미지 블록
	RECRUIT_IMAGE(10, FileType.IMAGES, false), // 클랜 홍보 이미지 (비율 자유)
	WAR_SHOT(10, FileType.IMAGES, false), // 클랜대전 결과 스크린샷
	BANNER(10, FileType.IMAGES, false), // 배너 (관리자)
	APPLY_FILE(10, FileType.IMAGES, true), // 지원서 파일 답 (티어 캡처 등) — 비공개, 그 공고 구단 · 올린 본인만
	TOURNAMENT_POSTER(10, FileType.IMAGES, false); // 대회 포스터 (#146)

	private static final long MB = 1024 * 1024;

	private final long maxBytes;
	private final Set<FileType> types;
	private final boolean isPrivate;

	UploadPurpose(int maxMb, Set<FileType> types, boolean isPrivate) {
		this.maxBytes = maxMb * MB;
		this.types = types;
		this.isPrivate = isPrivate;
	}

	public long maxBytes() {
		return maxBytes;
	}

	public long maxMb() {
		return maxBytes / MB;
	}

	public boolean allows(FileType type) {
		return types.contains(type);
	}

	public boolean isPrivate() {
		return isPrivate;
	}

}
