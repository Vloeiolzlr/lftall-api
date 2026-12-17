package com.lftall.player;

import static com.lftall.common.error.ApiException.invalid;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.common.Patch;
import com.lftall.common.error.ApiException;
import com.lftall.player.PlayerDtos.ManagedPlayer;
import com.lftall.player.PlayerDtos.PlayerPatch;
import com.lftall.player.PlayerDtos.PlayerProfile;
import com.lftall.player.PlayerRepository.PlayerData;
import com.lftall.translate.TranslationRepository.Target;
import com.lftall.translate.TranslationService;

/**
 * 관리자가 다루는 선수 프로필
 * - 회원 관리 (#100): 그 회원 프로필 보기 · 같은 칸 수정. 사진 · 하이라이트 썸네일은 지우기만 (새 파일로 바꾸면 400)
 * - 대신 등록 (#126, 2026-10-29 결정 — /player-proxy 1~10 모두 A): 운영자가 본인 허락을 받고 회원 없이 만든 프로필 (managed).
 *   같은 칸 + 연락처(contact, 로그인한 사람에게만 — discord 와 같은 규칙) + 허락 메모(필수, 관리자만).
 *   만 14세 이상 확인 필수. 사진은 그 관리자가 올린 파일.
 *   닉네임 중복 검사에서 빠짐 (본인이 같은 닉네임으로 가입 가능). 넘겨주기 = 가입 때 생긴 빈 프로필 대신 이 프로필을 그 회원에게 붙임
 */
@Service
public class ManagedPlayerService {

	private final PlayerRepository players;
	private final PlayerWriter writer;
	private final PlayerProfileMapper mapper;
	private final TranslationService translations;

	ManagedPlayerService(PlayerRepository players, PlayerWriter writer, PlayerProfileMapper mapper,
			TranslationService translations) {
		this.players = players;
		this.writer = writer;
		this.mapper = mapper;
		this.translations = translations;
	}

	/** 관리자 회원 관리 — 그 회원의 프로필 (본인이 보는 모양, 조회수 안 올림). 선수가 아니면 빈 값 (#100) */
	@Transactional(readOnly = true)
	public Optional<PlayerProfile> adminGet(UUID userId) {
		return players.findByUserId(userId).map(p -> mapper.toProfile(p, null, true));
	}

	/** 관리자 회원 관리 — 회원 PATCH 와 같은 칸 · 같은 검사, 사진은 지우기만 (#100) */
	@Transactional
	public PlayerProfile adminUpdate(UUID userId, PlayerPatch body) {
		PlayerData p = players.findByUserId(userId).orElseThrow(ApiException::notFound);
		writer.save(p, body, null);
		return mapper.toProfile(players.findById(p.id).orElseThrow(), null, true);
	}

	/** 관리자 목록 — 대신 등록한 프로필 전부 (최근 만든 순) */
	@Transactional(readOnly = true)
	public List<ManagedPlayer> managedList() {
		return players.findManaged().stream().map(this::managed).toList();
	}

	@Transactional(readOnly = true)
	public ManagedPlayer managedGet(UUID id) {
		return players.findById(id).filter(p -> p.managed).map(this::managed).orElseThrow(ApiException::notFound);
	}

	/** 만들기. body = PlayerProfile 과 같은 키 + contact · permissionNote · ageConfirmed. adminUserId = 사진 올린 사람 */
	@Transactional
	public ManagedPlayer managedCreate(PlayerPatch body, UUID adminUserId) {
		if (!Boolean.TRUE.equals(body.ageConfirmed())) {
			throw invalid("만 14세 이상인지 확인해 주세요 (ageConfirmed)");
		}
		String nick = PlayerWriter.text(body.nickname());
		if (nick == null) {
			throw invalid("닉네임을 입력해 주세요");
		}
		String note = permissionNote(body);
		String contact = PlayerWriter.text(body.contact());
		PlayerData p = players.findById(players.insertManaged(nick, note)).orElseThrow();
		writer.save(p, body, adminUserId);
		players.setManagedExtra(p.id, contact, note);
		return managedGet(p.id);
	}

	/** 고치기. 보낸 키만 바꿈 (contact · permissionNote 도). 허락 메모는 비울 수 없음 */
	@Transactional
	public ManagedPlayer managedUpdate(UUID id, PlayerPatch body, UUID adminUserId) {
		PlayerData p = players.lockManaged(id).orElseThrow(ApiException::notFound);
		String note = Patch.sent(body.permissionNote()) ? permissionNote(body) : p.permissionNote;
		String contact = Patch.sent(body.contact()) ? PlayerWriter.text(body.contact()) : p.contact;
		writer.save(p, body, adminUserId);
		players.setManagedExtra(p.id, contact, note);
		return managedGet(p.id);
	}

	/** 완전 삭제 (본인 요청). 올린 사진은 미사용 파일 정리가 지움 → 지운 닉네임 */
	@Transactional
	public String managedDelete(UUID id) {
		PlayerData p = players.lockManaged(id).orElseThrow(ApiException::notFound);
		players.deleteManaged(p.id);
		translations.remove(Target.PLAYER, p.id);
		return p.nickname;
	}

	/** 넘겨주기 결과 — overwritten = 그 회원이 저장했던 프로필을 지우고 덮어썼는지 */
	public record Handed(String nickname, boolean overwritten) {
	}

	/**
	 * 넘겨주기: 그 회원의 프로필 줄을 지우고 이 프로필을 붙임 (playerId 그대로).
	 * 이미 저장한 프로필이면 overwrite 일 때만 지움, 아니면 409 PROFILE_ALREADY_SAVED (#138).
	 * 신고로 숨겨진 프로필은 덮어쓰기 불가 409 PROFILE_HIDDEN, 닉네임이 다른 회원과 겹치면 409 NICKNAME_TAKEN
	 */
	@Transactional
	public Handed managedHandover(UUID id, UUID userId, boolean overwrite) {
		PlayerData p = players.lockManaged(id).orElseThrow(ApiException::notFound);
		PlayerData old = players.findByUserId(userId).orElse(null);
		boolean saved = old != null && old.firstSavedAt != null;
		if (saved && !overwrite) {
			throw new ApiException(HttpStatus.CONFLICT, "PROFILE_ALREADY_SAVED",
					"그 회원이 이미 프로필을 저장해서 넘겨줄 수 없습니다");
		}
		if (saved && old.hiddenAt != null) {
			throw new ApiException(HttpStatus.CONFLICT, "PROFILE_HIDDEN",
					"그 회원의 프로필이 신고로 숨겨져 있어 덮어쓸 수 없습니다");
		}
		try {
			players.attach(p.id, userId, old == null ? null : old.id);
		}
		catch (DuplicateKeyException e) {
			throw PlayerWriter.nicknameTaken();
		}
		return new Handed(p.nickname, saved);
	}

	private ManagedPlayer managed(PlayerData p) {
		return new ManagedPlayer(mapper.toProfile(p, null, true), p.permissionNote, p.createdAt);
	}

	private static String permissionNote(PlayerPatch body) {
		String note = PlayerWriter.text(body.permissionNote());
		if (note == null) {
			throw invalid("허락받은 곳 · 날짜를 허락 메모(permissionNote)에 적어 주세요");
		}
		return note;
	}

}
