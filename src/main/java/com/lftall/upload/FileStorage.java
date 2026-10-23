package com.lftall.upload;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * S3 호환 저장소 (로컬 RustFS · 운영 AWS S3 / Cloudflare R2). 설정은 application.yaml 의 lftall.storage.
 * - 공개 버킷: 누구나 주소로 읽음 (프로필 사진 · 로고 …)
 * - 비공개 버킷: 서명 URL 로만 읽음 (구단 인증 서류)
 */
@Component
public class FileStorage {

	private static final Logger log = LoggerFactory.getLogger(FileStorage.class);

	private final S3Client s3;
	private final S3Presigner presigner;
	private final String publicBucket;
	private final String privateBucket;
	private final String publicBaseUrl;
	private final boolean createBuckets;

	public FileStorage(@Value("${lftall.storage.endpoint:}") String endpoint,
			@Value("${lftall.storage.region}") String region,
			@Value("${lftall.storage.access-key}") String accessKey,
			@Value("${lftall.storage.secret-key}") String secretKey,
			@Value("${lftall.storage.public-bucket}") String publicBucket,
			@Value("${lftall.storage.private-bucket}") String privateBucket,
			@Value("${lftall.storage.public-base-url}") String publicBaseUrl,
			@Value("${lftall.storage.create-buckets:false}") boolean createBuckets) {
		var credentials = StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey));
		// RustFS · R2 는 주소에 버킷을 경로로 넣는 방식(path-style)이 안전
		var s3Config = S3Configuration.builder().pathStyleAccessEnabled(true).build();
		var client = S3Client.builder().region(Region.of(region)).credentialsProvider(credentials)
				.serviceConfiguration(s3Config);
		var pre = S3Presigner.builder().region(Region.of(region)).credentialsProvider(credentials)
				.serviceConfiguration(s3Config);
		if (!endpoint.isBlank()) { // 비어 있으면 AWS S3 기본 주소
			client.endpointOverride(URI.create(endpoint));
			pre.endpointOverride(URI.create(endpoint));
		}
		this.s3 = client.build();
		this.presigner = pre.build();
		this.publicBucket = publicBucket;
		this.privateBucket = privateBucket;
		this.publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
		this.createBuckets = createBuckets;
	}

	/** 파일 저장 */
	public void put(boolean isPrivate, String key, byte[] bytes, String contentType) {
		s3.putObject(r -> r.bucket(bucket(isPrivate)).key(key).contentType(contentType)
				.contentLength((long) bytes.length), RequestBody.fromBytes(bytes));
	}

	/** 저장 실패 정리용 (DB 기록이 실패했을 때) */
	public void delete(boolean isPrivate, String key) {
		s3.deleteObject(r -> r.bucket(bucket(isPrivate)).key(key));
	}

	/**
	 * 버킷 안 prefix 로 시작하는 파일 중 before 보다 먼저 올라간 것의 이름 — 기록 없는 파일 정리용 (8-6).
	 * 목록은 필요한 만큼만 페이지(1000개)씩 받아 옴. 개수 제한은 부르는 쪽에서 (#120: 기록 확인 뒤에 잘라야 함)
	 */
	public Stream<String> keysOlderThan(boolean isPrivate, String prefix, Instant before) {
		return s3.listObjectsV2Paginator(r -> r.bucket(bucket(isPrivate)).prefix(prefix)).contents().stream()
				.filter(o -> o.lastModified().isBefore(before))
				.map(o -> o.key());
	}

	/** 공개 파일 주소 */
	public String publicUrl(String key) {
		return publicBaseUrl + "/" + key;
	}

	/** 비공개 파일을 잠깐 열 수 있는 서명 URL */
	public String signedUrl(String key, Duration ttl) {
		return presigner.presignGetObject(r -> r.signatureDuration(ttl)
				.getObjectRequest(g -> g.bucket(privateBucket).key(key)))
				.url().toString();
	}

	private String bucket(boolean isPrivate) {
		return isPrivate ? privateBucket : publicBucket;
	}

	/** 로컬 · 테스트: 버킷이 없으면 만들고, 공개 버킷은 누구나 읽기 허용 (운영은 create-buckets: false) */
	@EventListener(ApplicationReadyEvent.class)
	void ensureBuckets() {
		if (!createBuckets) {
			return;
		}
		for (String b : new String[] { publicBucket, privateBucket }) {
			try {
				s3.headBucket(r -> r.bucket(b));
			}
			catch (NoSuchBucketException e) {
				s3.createBucket(r -> r.bucket(b));
				log.info("버킷 만듦: {}", b);
			}
		}
		String policy = """
				{"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"AWS":["*"]},\
				"Action":["s3:GetObject"],"Resource":["arn:aws:s3:::%s/*"]}]}""".formatted(publicBucket);
		s3.putBucketPolicy(r -> r.bucket(publicBucket).policy(policy));
	}

}
