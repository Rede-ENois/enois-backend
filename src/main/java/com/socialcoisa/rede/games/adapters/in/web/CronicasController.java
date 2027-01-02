package com.socialcoisa.rede.games.adapters.in.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.games.application.CronicasRpgService;
import com.socialcoisa.rede.games.application.CronicasRpgService.CronicasView;
import com.socialcoisa.rede.games.application.CronicasRpgService.ResgateEmissaoResult;
import com.socialcoisa.rede.games.application.CronicasRpgService.ResgateMissaoResult;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/** Crônicas de Énóis: estado do RPG e ações de exploração/combate validadas no servidor. */
@RestController
@RequestMapping("/experiencias/cronicas")
class CronicasController {

	record IniciarRequest(Integer expectedVersion, String classe) {
	}

	record AtributoRequest(Integer expectedVersion, String atributo) {
	}

	record ExpedicaoRequest(Integer expectedVersion, String zona, Long apostaOuro, Boolean confirmarRisco) {
	}

	record AcaoRequest(Integer expectedVersion, String acao, String itemId) {
	}

	record VersaoRequest(Integer expectedVersion) {
	}

	record ItemRequest(Integer expectedVersion, String itemId) {
	}

	record SlotRequest(Integer expectedVersion, String slot) {
	}

	record ReceitaRequest(Integer expectedVersion, String receitaId) {
	}

	record MissaoRequest(Integer expectedVersion, String missaoId) {
	}

	record ConquistaRequest(Integer expectedVersion, String conquistaId) {
	}

	private final CronicasRpgService rpg;
	private final CurrentUserResolver currentUserResolver;

	CronicasController(CronicasRpgService rpg, CurrentUserResolver currentUserResolver) {
		this.rpg = rpg;
		this.currentUserResolver = currentUserResolver;
	}

	@GetMapping
	CronicasView estado(@RequestHeader(value = "X-Session-Token", required = false) String token) {
		return rpg.estado(currentUserResolver.resolve(token).id().value());
	}

	@PostMapping("/iniciar")
	CronicasView iniciar(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) IniciarRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		IniciarRequest body = exigir(request, "Informe expectedVersion e classe.");
		return rpg.iniciar(userId, validarVersao(body.expectedVersion()), body.classe());
	}

	@PostMapping("/atributo")
	CronicasView atributo(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) AtributoRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		AtributoRequest body = exigir(request, "Informe expectedVersion e atributo.");
		return rpg.gastarAtributo(userId, validarVersao(body.expectedVersion()), body.atributo());
	}

	@PostMapping("/expedicao/iniciar")
	CronicasView iniciarExpedicao(
			@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) ExpedicaoRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		ExpedicaoRequest body = exigir(request, "Informe expectedVersion e zona.");
		return rpg.iniciarExpedicao(userId, validarVersao(body.expectedVersion()), body.zona(),
			body.apostaOuro(), body.confirmarRisco());
	}

	@PostMapping("/acao")
	CronicasView acao(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) AcaoRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		AcaoRequest body = exigir(request, "Informe expectedVersion e acao.");
		return rpg.acao(userId, validarVersao(body.expectedVersion()), body.acao(), body.itemId());
	}

	@PostMapping("/descansar")
	CronicasView descansar(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) VersaoRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		VersaoRequest body = exigir(request, "Informe expectedVersion.");
		return rpg.descansar(userId, validarVersao(body.expectedVersion()));
	}

	@PostMapping("/equipar")
	CronicasView equipar(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) ItemRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		ItemRequest body = exigir(request, "Informe expectedVersion e itemId.");
		return rpg.equipar(userId, validarVersao(body.expectedVersion()), body.itemId());
	}

	@PostMapping("/desequipar")
	CronicasView desequipar(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) SlotRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		SlotRequest body = exigir(request, "Informe expectedVersion e slot.");
		return rpg.desequipar(userId, validarVersao(body.expectedVersion()), body.slot());
	}

	@PostMapping("/loja/comprar")
	CronicasView comprar(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) ItemRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		ItemRequest body = exigir(request, "Informe expectedVersion e itemId.");
		return rpg.comprar(userId, validarVersao(body.expectedVersion()), body.itemId());
	}

	@PostMapping("/forjar")
	CronicasView forjar(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) ReceitaRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		ReceitaRequest body = exigir(request, "Informe expectedVersion e receitaId.");
		return rpg.forjar(userId, validarVersao(body.expectedVersion()), body.receitaId());
	}

	@PostMapping("/missao/resgatar")
	ResgateMissaoResult resgatarMissao(
			@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) MissaoRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		MissaoRequest body = exigir(request, "Informe expectedVersion e missaoId.");
		return rpg.resgatarMissao(userId, validarVersao(body.expectedVersion()), body.missaoId());
	}

	@PostMapping("/conquista/resgatar")
	ResgateEmissaoResult resgatarConquista(
			@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) ConquistaRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		ConquistaRequest body = exigir(request, "Informe expectedVersion e conquistaId.");
		return rpg.resgatarConquista(userId, validarVersao(body.expectedVersion()), body.conquistaId());
	}

	@PostMapping("/diaria/resgatar")
	ResgateEmissaoResult resgatarDiaria(
			@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) VersaoRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		VersaoRequest body = exigir(request, "Informe expectedVersion.");
		return rpg.resgatarDiaria(userId, validarVersao(body.expectedVersion()));
	}

	private static <T> T exigir(T request, String mensagem) {
		if (request == null) {
			throw new ApiException(400, "CRONICAS_REQUISICAO_INVALIDA", mensagem);
		}
		return request;
	}

	private static int validarVersao(Integer expectedVersion) {
		if (expectedVersion == null || expectedVersion < 0) {
			throw new ApiException(400, "CRONICAS_REQUISICAO_INVALIDA", "expectedVersion invalido.");
		}
		return expectedVersion;
	}
}
