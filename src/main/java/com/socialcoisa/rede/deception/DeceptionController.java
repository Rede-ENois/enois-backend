package com.socialcoisa.rede.deception;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.deception.DeceptionEvents.Evento;
import com.socialcoisa.rede.shared.web.AdminGuard;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/**
 * O painel do operador da camada de deception: eventos recentes, resumo e o relatório por origem.
 *
 * <p>É leitura de admin e nada mais: não há aqui caminho para denúncia automática, bloqueio em
 * massa nem exportação ativa. Quem decide o que fazer com o relatório é uma pessoa, com o registro
 * arquivado fora do servidor (o hash final é o que prova que o arquivo não mudou).</p>
 */
@RestController
class DeceptionController {

	private final DeceptionEvents eventos;
	private final DeceptionReport relatorios;
	private final CurrentUserResolver currentUserResolver;
	private final AdminGuard adminGuard;
	private final DeceptionSettings settings;
	private final DeceptionIntel intel;
	private final CanaryLedger cofre;

	DeceptionController(DeceptionEvents eventos, DeceptionReport relatorios,
			CurrentUserResolver currentUserResolver, AdminGuard adminGuard, DeceptionSettings settings,
			DeceptionIntel intel, CanaryLedger cofre) {
		this.eventos = eventos;
		this.relatorios = relatorios;
		this.currentUserResolver = currentUserResolver;
		this.adminGuard = adminGuard;
		this.settings = settings;
		this.intel = intel;
		this.cofre = cofre;
	}

	/** Eventos recentes (até 500) e o resumo por origem. Desligada, a camada não tem o que mostrar. */
	@GetMapping("/admin/deception/events")
	Map<String, Object> recentes(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam(value = "limit", defaultValue = "100") int limit) {
		adminGuard.requireAdmin(currentUserResolver.resolve(sessionToken));
		Map<String, Object> resposta = new LinkedHashMap<>();
		resposta.put("enabled", settings.enabled());
		resposta.put("porOrigem", eventos.porOrigemContagem());
		resposta.put("tentativasContraPayload", eventos.tentativasContraPayload().size());
		resposta.put("falsosPositivos", eventos.falsosPositivos());
		resposta.put("eventos", eventos.recentes(Math.min(500, Math.max(1, limit))));
		return resposta;
	}

	/**
	 * O agregado de inteligência: acesso, exposição, reprodução, interpretação e automação em fases
	 * separadas, por família, estratégia, variante e revisão. "Taxa" é numerador ÷ amostra; o
	 * "agenteLlmProvavel" é hipótese, nunca identidade.
	 */
	@GetMapping("/admin/deception/intel")
	Map<String, Object> intel(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		adminGuard.requireAdmin(currentUserResolver.resolve(sessionToken));
		return intel.resumo();
	}

	/** Canários já apresentados e as reproduções apuradas, com confiança e intervalo. */
	@GetMapping("/admin/deception/canarios")
	Map<String, Object> canarios(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam(value = "limit", defaultValue = "100") int limit) {
		adminGuard.requireAdmin(currentUserResolver.resolve(sessionToken));
		int teto = Math.min(500, Math.max(1, limit));
		Map<String, Object> resposta = new LinkedHashMap<>();
		resposta.put("apresentacoes", cofre.totalApresentacoes());
		resposta.put("reproducoes", cofre.totalReproducoes());
		resposta.put("apresentadas", cofre.apresentacoes(teto));
		resposta.put("apuradas", cofre.reproducoes(teto));
		resposta.put("observacao", "apresentação é exposição; só a aparição posterior é reprodução.");
		return resposta;
	}

	/**
	 * O operador marca uma reprodução como falso positivo (o canário voltou porque o cliente ecoa o
	 * corpo, não porque leu). A marca fica no evento, com a cadeia de hash refeita.
	 */
	@PutMapping("/admin/deception/canarios/{canario}/classificacao")
	Evento classificarCanario(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String canario, @RequestBody ClassificacaoRequest request) {
		adminGuard.requireAdmin(currentUserResolver.resolve(sessionToken));
		if (!"falso_positivo".equals(request.classificacao()) && !"remover".equals(request.classificacao())) {
			throw new ApiException(400, "DECEPTION_CLASSIFICACAO_INVALIDA", "Use falso_positivo ou remover.");
		}
		Evento marcado = eventos.marcaCanario(canario, "falso_positivo".equals(request.classificacao()));
		if (marcado == null) {
			throw new ApiException(404, "DECEPTION_CANARIO_NAO_ENCONTRADO", "Nenhuma aparição deste canário.");
		}
		return marcado;
	}

	/** O relatório de uma origem, com a linha do tempo e a conferência de integridade da cadeia. */
	@GetMapping("/admin/deception/reports/{origem}")
	Map<String, Object> relatorio(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String origem) {
		adminGuard.requireAdmin(currentUserResolver.resolve(sessionToken));
		Map<String, Object> relatorio = relatorios.paraOrigem(origem, eventos);
		if (relatorio == null) {
			throw new ApiException(404, "DECEPTION_ORIGEM_SEM_EVENTOS", "Nenhum evento desta origem.");
		}
		relatorio.put("hashDoRelatorio", DeceptionReport.hashDoRelatorio(relatorio));
		return relatorio;
	}

	/**
	 * O operador marca (ou desmarca) um evento como falso positivo: o sinal de interação com o
	 * payload é fraco, e a marca fica no evento com a cadeia de hash refeita.
	 */
	@PutMapping("/admin/deception/eventos/{id}/classificacao")
	Evento marcar(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id, @RequestBody ClassificacaoRequest request) {
		adminGuard.requireAdmin(currentUserResolver.resolve(sessionToken));
		boolean falsoPositivo = "falso_positivo".equals(request.classificacao());
		if (!falsoPositivo && !"remover".equals(request.classificacao())) {
			throw new ApiException(400, "DECEPTION_CLASSIFICACAO_INVALIDA",
				"Use falso_positivo ou remover.");
		}
		Evento marcado = eventos.marca(id, falsoPositivo);
		if (marcado == null) {
			throw new ApiException(404, "DECEPTION_EVENTO_NAO_ENCONTRADO", "Nenhum evento com este id.");
		}
		return marcado;
	}

	record ClassificacaoRequest(String classificacao) {
	}

	/** Um evento cru, para quem confere a linha no relatório. */
	@GetMapping("/admin/deception/eventos/{id}")
	Evento evento(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id) {
		adminGuard.requireAdmin(currentUserResolver.resolve(sessionToken));
		for (Evento evento : eventos.recentes(500)) {
			if (evento.id().equals(id)) {
				return evento;
			}
		}
		throw new ApiException(404, "DECEPTION_EVENTO_NAO_ENCONTRADO", "Nenhum evento com este id.");
	}
}