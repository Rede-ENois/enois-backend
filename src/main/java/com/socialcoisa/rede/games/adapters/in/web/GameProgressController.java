package com.socialcoisa.rede.games.adapters.in.web;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.games.application.GameProgressService;
import com.socialcoisa.rede.games.domain.Game;
import com.socialcoisa.rede.games.domain.GameProgress;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/**
 * O progresso dos jogos vinculado à conta: ler e gravar o estado de um jogo para quem está
 * logado, e gerenciar o vínculo pelo qual o jogo pede (enois:link, com consentimento na
 * plataforma) e a pessoa pode desfazer. O estado é OPACO — o jogo manda o que quiser (JSON do
 * cliente) e o servidor guarda; a leitura sem estado nenhum devolve `progresso: null` (o jogo
 * começa do zero do lado dele). Último estado vence no PUT; escrita de conta restrita passa pelo
 * portão de moderação, como toda escrita de conteúdo. Gravar exige o vínculo: o PUT sozinho não
 * cria vínculo, e desvincular apaga o progresso guardado e impede novos tokens de identidade.
 */
@RestController
class GameProgressController {

	private final GameProgressService progress;
	private final CurrentUserResolver currentUserResolver;
	private final com.socialcoisa.rede.shared.sanctions.SanctionGate sanctionGate;

	GameProgressController(GameProgressService progress, CurrentUserResolver currentUserResolver,
			com.socialcoisa.rede.shared.sanctions.SanctionGate sanctionGate) {
		this.progress = progress;
		this.currentUserResolver = currentUserResolver;
		this.sanctionGate = sanctionGate;
	}

	@GetMapping("/games/{gameId}/progresso")
	Map<String, Object> find(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String gameId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		Optional<GameProgress> existente = progress.find(gameId, user.id().value());
		// Map.of não aceita valor nulo, e "sem progresso" é exatamente um valor nulo na resposta.
		// O carimbo vai junto: o cliente confere "o estado do servidor é mais novo que o meu?".
		Map<String, Object> resposta = new HashMap<>();
		resposta.put("gameId", gameId);
		resposta.put("progresso", existente.map(GameProgressController::stateOf).orElse(null));
		resposta.put("updatedAt", existente.map(p -> p.updatedAt().toString()).orElse(null));
		return resposta;
	}

	@PutMapping("/games/{gameId}/progresso")
	Map<String, Object> save(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String gameId, @RequestBody SaveProgressRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		sanctionGate.requireNotRestricted(user.id().value());
		var salvo = progress.save(gameId, user.id().value(), request == null ? null : request.state());
		return Map.of("gameId", gameId, "progresso", stateOf(salvo), "updatedAt", salvo.updatedAt().toString());
	}

	/** Aceita o vínculo do jogo com a conta (consentimento do `enois:link`). */
	@PutMapping("/games/{gameId}/vinculo")
	Map<String, Object> link(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String gameId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		sanctionGate.requireNotRestricted(user.id().value());
		progress.link(gameId, user.id().value());
		return Map.of("gameId", gameId, "vinculado", true);
	}

	/** Desfaz o vínculo: apaga o progresso guardado e para de emitir identidade para o jogo. */
	@DeleteMapping("/games/{gameId}/vinculo")
	Map<String, Object> unlink(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String gameId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		progress.unlink(gameId, user.id().value());
		return Map.of("gameId", gameId, "vinculado", false);
	}

	/** Jogos vinculados à conta, do mais recente para o mais antigo. */
	@GetMapping("/games/vinculados")
	List<Map<String, String>> linked(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return progress.linked(user.id().value()).stream().map(GameProgressController::vinculo).toList();
	}

	private static Map<String, String> vinculo(Game game) {
		Map<String, String> linha = new LinkedHashMap<>();
		linha.put("id", game.id());
		linha.put("slug", game.slug());
		linha.put("title", game.title());
		linha.put("cover", game.cover());
		linha.put("url", game.url());
		return linha;
	}

	private static String stateOf(GameProgress p) {
		return p.state();
	}

	record SaveProgressRequest(String state) {
	}
}
