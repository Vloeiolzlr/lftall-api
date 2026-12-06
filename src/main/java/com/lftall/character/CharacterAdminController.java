package com.lftall.character;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.admin.AdminRepository.Admin;
import com.lftall.admin.AdminService;
import com.lftall.admin.AuditLog;
import com.lftall.admin.AuditLog.Category;
import com.lftall.admin.AuditLog.Tone;
import com.lftall.auth.SessionService.AuthSession;
import com.lftall.character.CharacterController.GameCharacter;
import com.lftall.common.Codes.Game;
import com.lftall.common.error.ApiException;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 관리자 「캐릭터 관리」 (#163) — /api/admin/** 라 SecurityConfig 에서 ADMIN 만, 아니면 404. 처리마다 처리 기록(audit_log).
 * GET    /api/admin/characters?game=OW2          → GameCharacter[] (지운 것 포함, deleted: true)
 * POST   /api/admin/characters { game, name, nameEn, id? } → 201 GameCharacter
 *        id 를 안 보내면 영어 이름으로 만듦 ("Jetpack Cat" → jetpack-cat). 지운 id 면 되살림 (이름은 새로 보낸 값).
 *        살아 있는 같은 id · 같은 한국어 이름이 있으면 409 CHARACTER_EXISTS
 * DELETE /api/admin/characters/{game}/{id}       → 204 (목록에서 빠짐, 자동 갱신도 되살리지 않음. 이미 고른 프로필은 다음 저장 때 빠짐)
 */
@RestController
@RequestMapping("/api/admin/characters")
public class CharacterAdminController {

	public record AddBody(String game, String name, String nameEn, String id) {
	}

	private final AdminService admins;
	private final CharacterRepository characters;
	private final AuditLog audit;

	public CharacterAdminController(AdminService admins, CharacterRepository characters, AuditLog audit) {
		this.admins = admins;
		this.characters = characters;
		this.audit = audit;
	}

	@GetMapping
	public List<GameCharacter> list(@AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String game) {
		admins.current(me);
		return characters.all(game(game).name()).stream()
				.map(r -> new GameCharacter(r.slug(), r.nameKo(), r.nameEn(), r.deleted() ? Boolean.TRUE : null))
				.toList();
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	@Transactional
	public GameCharacter add(@AuthenticationPrincipal AuthSession me, @RequestBody(required = false) AddBody body,
			HttpServletRequest req) {
		Admin admin = admins.current(me);
		if (body == null) {
			throw invalid("game · name · nameEn 을 보내 주세요");
		}
		Game game = game(body.game());
		String name = name(body.name(), "name");
		String nameEn = name(body.nameEn(), "nameEn");
		String slug = body.id() == null || body.id().isBlank() ? HttpCharacterSource.slugOf(nameEn) : body.id().trim();
		if (!slug.matches("[a-z0-9]+(-[a-z0-9]+)*") || slug.length() > 40) {
			throw invalid("id 는 영어 소문자 · 숫자 · '-' 40자까지입니다");
		}
		boolean taken = characters.active(game.name()).stream()
				.anyMatch(r -> r.slug().equals(slug) || r.nameKo().equalsIgnoreCase(name));
		if (taken) {
			throw new ApiException(HttpStatus.CONFLICT, "CHARACTER_EXISTS", "이미 목록에 있는 캐릭터입니다");
		}
		characters.upsertAdmin(game.name(), slug, name, nameEn);
		audit.write(admin, new AuditLog.Entry("캐릭터 추가", Category.SITE, Tone.approve, "character",
				game.name() + "/" + slug, game.label() + " · " + name, null, null), req.getRemoteAddr());
		return new GameCharacter(slug, name, nameEn, null);
	}

	@DeleteMapping("/{game}/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@Transactional
	public void delete(@AuthenticationPrincipal AuthSession me, @PathVariable String game, @PathVariable String id,
			HttpServletRequest req) {
		Admin admin = admins.current(me);
		Game g = game(game);
		CharacterRepository.Row r = characters.find(g.name(), id).filter(c -> !c.deleted())
				.orElseThrow(ApiException::notFound);
		characters.softDelete(g.name(), id);
		audit.write(admin, new AuditLog.Entry("캐릭터 삭제", Category.SITE, Tone.hide, "character",
				g.name() + "/" + id, g.label() + " · " + r.nameKo(), null, null), req.getRemoteAddr());
	}

	private static Game game(String value) {
		return Game.parse(value).orElseThrow(() -> invalid("게임(game)을 확인해 주세요"));
	}

	private static String name(String value, String field) {
		String v = value == null ? "" : value.strip();
		if (v.isEmpty() || v.length() > 30) {
			throw invalid(field + " 는 1~30자입니다");
		}
		return v;
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

}
