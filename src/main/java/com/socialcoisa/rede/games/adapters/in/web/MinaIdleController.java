package com.socialcoisa.rede.games.adapters.in.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.games.application.MinaIdleService;
import com.socialcoisa.rede.games.application.MinaIdleService.MinaView;
import com.socialcoisa.rede.games.application.MinaIdleService.ResgateResult;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/** Mina Infinita: leitura com prévia de tick e ações validadas no servidor. */
@RestController
@RequestMapping("/experiencias/mina")
class MinaIdleController {

	record CliquesRequest(Integer expectedVersion, Integer cliques) {
	}

	record MelhorarRequest(Integer expectedVersion, String melhoriaId) {
	}

	record EscavarRequest(Integer expectedVersion) {
	}

	record ResgatarRequest(Integer expectedVersion, String marcoId) {
	}

	private final MinaIdleService mina;
	private final CurrentUserResolver currentUserResolver;

	MinaIdleController(MinaIdleService mina, CurrentUserResolver currentUserResolver) {
		this.mina = mina;
		this.currentUserResolver = currentUserResolver;
	}

	@GetMapping
	MinaView estado(@RequestHeader(value = "X-Session-Token", required = false) String token) {
		return mina.estado(currentUserResolver.resolve(token).id().value());
	}

	@PostMapping("/minerar")
	MinaView minerar(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) CliquesRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		if (request == null) {
			throw new ApiException(400, "MINA_REQUISICAO_INVALIDA", "Informe expectedVersion e cliques.");
		}
		return mina.minerar(userId, validarVersao(request.expectedVersion()), request.cliques());
	}

	@PostMapping("/golpear")
	MinaView golpear(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) CliquesRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		if (request == null) {
			throw new ApiException(400, "MINA_REQUISICAO_INVALIDA", "Informe expectedVersion e cliques.");
		}
		return mina.golpear(userId, validarVersao(request.expectedVersion()), request.cliques());
	}

	@PostMapping("/melhorar")
	MinaView melhorar(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) MelhorarRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		if (request == null) {
			throw new ApiException(400, "MINA_REQUISICAO_INVALIDA", "Informe expectedVersion e melhoriaId.");
		}
		return mina.melhorar(userId, validarVersao(request.expectedVersion()), request.melhoriaId());
	}

	@PostMapping("/escavar")
	MinaView escavar(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) EscavarRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		if (request == null) {
			throw new ApiException(400, "MINA_REQUISICAO_INVALIDA", "Informe expectedVersion.");
		}
		return mina.escavar(userId, validarVersao(request.expectedVersion()));
	}

	@PostMapping("/resgatar")
	ResgateResult resgatar(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) ResgatarRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		if (request == null) {
			throw new ApiException(400, "MINA_REQUISICAO_INVALIDA", "Informe expectedVersion e marcoId.");
		}
		return mina.resgatar(userId, validarVersao(request.expectedVersion()), request.marcoId());
	}

	private static int validarVersao(Integer expectedVersion) {
		if (expectedVersion == null || expectedVersion < 0) {
			throw new ApiException(400, "MINA_REQUISICAO_INVALIDA", "expectedVersion invalido.");
		}
		return expectedVersion;
	}
}
