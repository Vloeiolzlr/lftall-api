package com.lftall.upload;

import java.io.IOException;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.lftall.common.error.ApiException;
import com.lftall.site.VisitService;

/**
 * 공용 업로드: 용도 · 크기 · 형식 확인 → 저장소에 저장 → uploads 표에 기록 → 주소 돌려줌.
 * - 공개 파일: 저장소(운영은 CDN) 주소
 * - 인증 서류: {api-url}/api/admin/uploads/{id} — 관리자만 열 수 있고, 열면 5분짜리 서명 URL 로 이동
 * - 지원서 파일: {api-url}/api/applications/files/{id} — 올린 본인 · 그 지원을 받은 구단만, 열면 5분짜리 서명 URL (#102)
 * - 비회원 지원서 파일 (#231): 주인 없이 IP 해시만. 같은 IP 10분 10개 · 하루 50개까지
 */
@Service
public class UploadService {

	static final Duration SIGNED_URL_TTL = Duration.ofMinutes(5);
	private static final String APPLY_FILE_PATH = "/api/applications/files/";
	/** 비회원 업로드 횟수 제한 — 같은 IP 10분 · 하루 (#231) */
	static final int GUEST_TEN_MINUTES = 10;
	static final int GUEST_DAY = 50;

	private final FileStorage storage;
	private final UploadRepository uploads;
	private final String apiUrl;
	private final VisitService visits;

	public UploadService(FileStorage storage, UploadRepository uploads, @Value("${lftall.api-url}") String apiUrl,
			VisitService visits) {
		this.storage = storage;
		this.uploads = uploads;
		this.apiUrl = apiUrl.replaceAll("/+$", "");
		this.visits = visits;
	}

	public String upload(UUID ownerUserId, String purposeValue, MultipartFile file) {
		return upload(ownerUserId, null, parsePurpose(purposeValue), file);
	}

	/** 관리자 배너 이미지 (POST /api/admin/uploads, #49) — 용도는 BANNER 로 고정 */
	public String uploadBanner(UUID adminUserId, MultipartFile file) {
		return upload(adminUserId, null, UploadPurpose.BANNER, file);
	}

	/**
	 * 비회원 지원서 파일 (POST /api/uploads/guest, #231) — 용도는 APPLY_FILE 만 (다른 값이면 400 INVALID_PURPOSE).
	 * 같은 IP 10분 10개 · 하루 50개 넘으면 429 TOO_MANY_REQUESTS
	 */
	public String uploadGuest(String ip, String purposeValue, MultipartFile file) {
		if (parsePurpose(purposeValue) != UploadPurpose.APPLY_FILE) {
			throw bad("INVALID_PURPOSE", "업로드 용도(purpose)를 확인해 주세요");
		}
		byte[] ipHash = visits.guestIpHash(ip);
		int[] recent = uploads.guestCounts(ipHash);
		if (recent[0] >= GUEST_TEN_MINUTES || recent[1] >= GUEST_DAY) {
			throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_REQUESTS", "파일을 너무 많이 올렸어요. 잠시 뒤에 다시 해 주세요");
		}
		return upload(null, ipHash, UploadPurpose.APPLY_FILE, file);
	}

	private String upload(UUID ownerUserId, byte[] guestIpHash, UploadPurpose purpose, MultipartFile file) {
		if (file == null || file.isEmpty()) {
			throw bad("FILE_REQUIRED", "파일을 선택해 주세요");
		}
		if (file.getSize() > purpose.maxBytes()) {
			throw bad("FILE_TOO_LARGE", "파일은 " + purpose.maxMb() + "MB 까지 올릴 수 있습니다");
		}
		byte[] bytes = read(file);
		FileType type = FileType.detect(bytes).filter(purpose::allows)
				.orElseThrow(() -> bad("UNSUPPORTED_FILE_TYPE", purpose == UploadPurpose.VERIFY_DOC
						? "PDF · PNG · JPG · WEBP 파일만 올릴 수 있습니다"
						: "PNG · JPG · WEBP 이미지만 올릴 수 있습니다"));
		FileType.Size size = null;
		if (type.isImage()) {
			size = type.imageSize(bytes).orElseThrow(() -> bad("INVALID_FILE", "이미지 파일이 손상되었습니다"));
		}

		// 저장 이름은 원래 파일 이름을 쓰지 않음 (한글 · 특수문자 · 개인정보) → 용도/랜덤.확장자
		String key = purpose.name().toLowerCase().replace('_', '-') + "/" + UUID.randomUUID() + "." + type.ext();
		storage.put(purpose.isPrivate(), key, bytes, type.contentType());
		UUID id;
		try {
			id = uploads.insert(ownerUserId, guestIpHash, purpose, key, type.contentType(), bytes.length,
					size == null ? null : size.width(), size == null ? null : size.height());
		}
		catch (RuntimeException e) {
			storage.delete(purpose.isPrivate(), key); // 기록이 안 됐으면 파일도 지움
			throw e;
		}
		if (purpose == UploadPurpose.APPLY_FILE) {
			return applyFileUrl(id);
		}
		return purpose.isPrivate() ? apiUrl + "/api/admin/uploads/" + id : storage.publicUrl(key);
	}

	/** 지원서 파일 주소 — 답에는 이 주소가 저장됨 */
	public String applyFileUrl(UUID uploadId) {
		return apiUrl + APPLY_FILE_PATH + uploadId;
	}

	/** 지원서 파일 주소 → 업로드 id. 우리 주소 모양이 아니면 빈 값 */
	public Optional<UUID> applyFileId(String url) {
		String prefix = apiUrl + APPLY_FILE_PATH;
		if (url == null || !url.startsWith(prefix)) {
			return Optional.empty();
		}
		try {
			return Optional.of(UUID.fromString(url.substring(prefix.length())));
		}
		catch (IllegalArgumentException e) {
			return Optional.empty();
		}
	}

	/** 관리자: 인증 서류를 여는 서명 URL. 없거나 다른 파일이면 404 (지원서 파일은 관리자도 못 봄) */
	public String signedUrl(UUID uploadId) {
		return uploads.verifyDocKey(uploadId)
				.map(key -> storage.signedUrl(key, SIGNED_URL_TTL))
				.orElseThrow(ApiException::notFound);
	}

	/** 지원서 파일을 여는 서명 URL — 누가 볼 수 있는지는 ApplicationService 가 먼저 확인. 없으면 404 */
	public String applyFileSignedUrl(UUID uploadId) {
		return uploads.applyFileKey(uploadId)
				.map(key -> storage.signedUrl(key, SIGNED_URL_TTL))
				.orElseThrow(ApiException::notFound);
	}

	private static UploadPurpose parsePurpose(String value) {
		try {
			UploadPurpose p = UploadPurpose.valueOf(value == null ? "" : value.trim());
			if (p == UploadPurpose.BANNER) { // 배너는 관리자 주소(/api/admin/uploads)에서만
				throw new IllegalArgumentException();
			}
			return p;
		}
		catch (IllegalArgumentException e) {
			throw bad("INVALID_PURPOSE", "업로드 용도(purpose)를 확인해 주세요");
		}
	}

	private static byte[] read(MultipartFile file) {
		try {
			return file.getBytes();
		}
		catch (IOException e) {
			throw bad("INVALID_FILE", "파일을 읽지 못했습니다");
		}
	}

	private static ApiException bad(String code, String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, code, message);
	}

}
