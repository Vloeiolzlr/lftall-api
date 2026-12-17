package com.lftall.upload;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.lftall.common.error.ApiException;

/**
 * "이 회원이 이 용도로 직접 올린 파일인가" 확인 (#227). 공고 이미지 · 프로필 사진 · 로고 · 모집 사진 · 대회 포스터 ·
 * 대전 스크린샷 · 인증 서류 · 지원서 파일이 같이 씀. 남이 올린 파일 주소를 붙여 넣는 것을 막음
 */
@Component
public class OwnedUploads {

	private final UploadRepository uploads;
	private final FileStorage storage;

	public OwnedUploads(UploadRepository uploads, FileStorage storage) {
		this.uploads = uploads;
		this.storage = storage;
	}

	/** 공개 파일 주소가 우리 저장소 주소이고, 이 회원이 이 용도로 올린 것인지 */
	public boolean isOwnPublic(UUID userId, UploadPurpose purpose, String url) {
		String prefix = storage.publicUrl("");
		return url != null && url.startsWith(prefix)
				&& uploads.ownsPublic(userId, purpose, url.substring(prefix.length()));
	}

	/** isOwnPublic 이 아니면 400 INVALID_UPLOAD (message 는 화면에 그대로) */
	public void requireOwnPublic(UUID userId, UploadPurpose purpose, String url, String message) {
		if (!isOwnPublic(userId, purpose, url)) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_UPLOAD", message);
		}
	}

	/** 비공개 파일(인증 서류 · 지원서 파일)을 이 회원이 이 용도로 올렸는지 */
	public boolean isOwnPrivate(UUID userId, UploadPurpose purpose, UUID uploadId) {
		return uploads.ownsPrivate(userId, purpose, uploadId);
	}

}
