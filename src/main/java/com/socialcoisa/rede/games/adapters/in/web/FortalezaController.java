package com.socialcoisa.rede.games.adapters.in.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.games.application.FortalezaService;
import com.socialcoisa.rede.games.application.FortalezaService.FortalezaView;
import com.socialcoisa.rede.games.application.FortalezaService.OndaResultado;
import com.socialcoisa.rede.games.application.FortalezaService.RankingView;
import com.socialcoisa.rede.games.application.FortalezaService.ResgateResult;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/** Última Fortaleza: estado, partidas, torres, ondas simuladas no servidor, desafio e ranking. */
@RestController
@RequestMapping("/experiencias/fortaleza")
class FortalezaController {

	record PartidaRequest(Integer expectedVersion, String mapa, String dificuldade) {
	}

	record DesafioRequest(Integer expectedVersion, Integer entradaFaiscas, Boolean confirmarEntrada) {
	}

	record TorreRequest(Integer expectedVersion, String tipo, Integer x, Integer y) {
	}

	record MelhorarRequest(Integer expectedVersion, Integer torreId) {
	}

	record EspecializarRequest(Integer expectedVersion, Integer torreId, String especializacao) {
	}

	record VenderRequest(Integer expectedVersion, Integer torreId) {
	}

	record VersaoRequest(Integer expectedVersion) {
	}

	record ConquistaRequest(Integer expectedVersion, String conquistaId) {
	}

	private final FortalezaService fortaleza;
	private final CurrentUserResolver currentUserResolver;

	FortalezaController(FortalezaService fortaleza, CurrentUserResolver currentUserResolver) {
		this.fortaleza = fortaleza;
		this.currentUserResolver = currentUserResolver;
	}

	@GetMapping
	FortalezaView estado(@RequestHeader(value = "X-Session-Token", required = false) String token) {
		return fortaleza.estado(currentUserResolver.resolve(token).id().value());
	}

	@PostMapping("/partida")
	FortalezaView partida(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) PartidaRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		PartidaRequest body = exigir(request, "Informe expectedVersion, mapa e dificuldade.");
		return fortaleza.iniciarPartida(userId, validarVersao(body.expectedVersion()), body.mapa(),
			body.dificuldade());
	}

	@PostMapping("/desafio/iniciar")
	FortalezaView desafio(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) DesafioRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		DesafioRequest body = exigir(request, "Informe expectedVersion.");
		return fortaleza.iniciarDesafio(userId, validarVersao(body.expectedVersion()), body.entradaFaiscas(),
			body.confirmarEntrada());
	}

	@PostMapping("/onda/iniciar")
	OndaResultado onda(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) VersaoRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		VersaoRequest body = exigir(request, "Informe expectedVersion.");
		return fortaleza.iniciarOnda(userId, validarVersao(body.expectedVersion()));
	}

	@PostMapping("/torre")
	FortalezaView construir(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) TorreRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		TorreRequest body = exigir(request, "Informe expectedVersion, tipo, x e y.");
		return fortaleza.construirTorre(userId, validarVersao(body.expectedVersion()), body.tipo(), body.x(),
			body.y());
	}

	@PostMapping("/torre/melhorar")
	FortalezaView melhorar(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) MelhorarRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		MelhorarRequest body = exigir(request, "Informe expectedVersion e torreId.");
		return fortaleza.melhorarTorre(userId, validarVersao(body.expectedVersion()), body.torreId());
	}

	@PostMapping("/torre/especializar")
	FortalezaView especializar(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) EspecializarRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		EspecializarRequest body = exigir(request, "Informe expectedVersion, torreId e especializacao.");
		return fortaleza.especializarTorre(userId, validarVersao(body.expectedVersion()), body.torreId(),
			body.especializacao());
	}

	@PostMapping("/torre/vender")
	FortalezaView vender(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) VenderRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		VenderRequest body = exigir(request, "Informe expectedVersion e torreId.");
		return fortaleza.venderTorre(userId, validarVersao(body.expectedVersion()), body.torreId());
	}

	@PostMapping("/abandonar")
	FortalezaView abandonar(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) VersaoRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		VersaoRequest body = exigir(request, "Informe expectedVersion.");
		return fortaleza.abandonar(userId, validarVersao(body.expectedVersion()));
	}

	@PostMapping("/conquista/resgatar")
	ResgateResult resgatarConquista(
			@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) ConquistaRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		ConquistaRequest body = exigir(request, "Informe expectedVersion e conquistaId.");
		return fortaleza.resgatarConquista(userId, validarVersao(body.expectedVersion()), body.conquistaId());
	}

	@PostMapping("/desafio/resgatar")
	ResgateResult resgatarDesafio(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) VersaoRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		VersaoRequest body = exigir(request, "Informe expectedVersion.");
		return fortaleza.resgatarDesafio(userId, validarVersao(body.expectedVersion()));
	}

	@GetMapping("/ranking")
	RankingView ranking(@RequestParam(name = "mapa", required = false) String mapa,
			@RequestParam(name = "dificuldade", required = false) String dificuldade) {
		return fortaleza.ranking(mapa, dificuldade);
	}

	private static <T> T exigir(T request, String mensagem) {
		if (request == null) {
			throw new ApiException(400, "FORTALEZA_REQUISICAO_INVALIDA", mensagem);
		}
		return request;
	}

	private static int validarVersao(Integer expectedVersion) {
		if (expectedVersion == null || expectedVersion < 0) {
			throw new ApiException(400, "FORTALEZA_REQUISICAO_INVALIDA", "expectedVersion invalido.");
		}
		return expectedVersion;
	}
}
