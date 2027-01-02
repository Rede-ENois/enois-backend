package com.socialcoisa.rede.games.adapters.in.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.games.application.ExperienciaPersistentStateService;
import com.socialcoisa.rede.games.application.ExperienciaPersistentStateService.StateView;
import com.socialcoisa.rede.games.domain.ExperienciaPersistente;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

import tools.jackson.databind.JsonNode;

/** Estado persistente dos jogos de longa duração (leitura e gravação com versão otimista). */
@RestController
@RequestMapping("/experiencias")
class ExperienciaPersistentController {

	record EstadoRequest(Integer expectedVersion, JsonNode state) {
	}

	private final ExperienciaPersistentStateService states;
	private final CurrentUserResolver currentUserResolver;

	ExperienciaPersistentController(ExperienciaPersistentStateService states,
			CurrentUserResolver currentUserResolver) {
		this.states = states;
		this.currentUserResolver = currentUserResolver;
	}

	@GetMapping("/{game}/estado")
	StateView estado(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@PathVariable("game") String game) {
		String userId = currentUserResolver.resolve(token).id().value();
		return states.get(userId, requireGame(game));
	}

	@PutMapping("/{game}/estado")
	StateView salvarEstado(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@PathVariable("game") String game, @RequestBody(required = false) EstadoRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		if (request == null || request.expectedVersion() == null) {
			throw new ApiException(400, "EXPERIENCIA_ESTADO_INVALIDO",
				"Informe expectedVersion e state.");
		}
		return states.save(userId, requireGame(game), request.expectedVersion(), request.state());
	}

	private static ExperienciaPersistente requireGame(String game) {
		return ExperienciaPersistente.from(game)
			.orElseThrow(() -> new ApiException(400, "EXPERIENCIA_PERSISTENTE_DESCONHECIDA",
				"Jogo persistente desconhecido."));
	}
}
