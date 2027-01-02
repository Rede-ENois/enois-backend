package com.socialcoisa.rede.games.adapters.in.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.games.application.TavernaIdleService;
import com.socialcoisa.rede.games.application.TavernaIdleService.ResgateResult;
import com.socialcoisa.rede.games.application.TavernaIdleService.TavernaView;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/** Taverna Idle: leitura com previa de tick e acoes validadas no servidor. */
@RestController
@RequestMapping("/experiencias/taverna")
class TavernaIdleController {

	record MelhorarRequest(Integer expectedVersion, String melhoriaId) {
	}

	record ContratarRequest(Integer expectedVersion, String funcionarioId) {
	}

	record ResgatarRequest(Integer expectedVersion, String objetivoId) {
	}

	private final TavernaIdleService taverna;
	private final CurrentUserResolver currentUserResolver;

	TavernaIdleController(TavernaIdleService taverna, CurrentUserResolver currentUserResolver) {
		this.taverna = taverna;
		this.currentUserResolver = currentUserResolver;
	}

	@GetMapping
	TavernaView estado(@RequestHeader(value = "X-Session-Token", required = false) String token) {
		return taverna.estado(currentUserResolver.resolve(token).id().value());
	}

	@PostMapping("/melhorar")
	TavernaView melhorar(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) MelhorarRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		if (request == null) {
			throw new ApiException(400, "TAVERNA_REQUISICAO_INVALIDA", "Informe expectedVersion e melhoriaId.");
		}
		return taverna.melhorar(userId, validarVersao(request.expectedVersion()), request.melhoriaId());
	}

	@PostMapping("/contratar")
	TavernaView contratar(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) ContratarRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		if (request == null) {
			throw new ApiException(400, "TAVERNA_REQUISICAO_INVALIDA", "Informe expectedVersion e funcionarioId.");
		}
		return taverna.contratar(userId, validarVersao(request.expectedVersion()), request.funcionarioId());
	}

	@PostMapping("/resgatar")
	ResgateResult resgatar(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) ResgatarRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		if (request == null) {
			throw new ApiException(400, "TAVERNA_REQUISICAO_INVALIDA", "Informe expectedVersion e objetivoId.");
		}
		return taverna.resgatar(userId, validarVersao(request.expectedVersion()), request.objetivoId());
	}

	private static int validarVersao(Integer expectedVersion) {
		if (expectedVersion == null || expectedVersion < 0) {
			throw new ApiException(400, "TAVERNA_REQUISICAO_INVALIDA", "expectedVersion invalido.");
		}
		return expectedVersion;
	}
}
