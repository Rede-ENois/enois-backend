package com.socialcoisa.rede.shared.observability;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.shared.web.AdminGuard;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/**
 * Gate de diagnóstico da latência de entrega (feed, perfil, mensagens), com os números do próprio
 * pod.
 *
 * <p><b>Só admin, e por dois cadeados:</b> {@code AdminRouteInterceptor} já recusa qualquer
 * {@code /admin/**} antes do MVC e este controller repete a checagem com {@link AdminGuard}. A
 * resposta mostra o ritmo do serviço inteiro — rota mais lenta, volume por rota —, que é informação
 * de operação, não de cliente.</p>
 *
 * <p>A janela é a do processo (desde o último reinício), e não N minutos: o Micrometer acumula.
 * O {@code minutos} pedido serve para recusar intervalo fora de faixa com erro claro; quando ele é
 * maior que a idade do processo, a resposta marca {@code janelaCurta}. Tendência por janela
 * continua no Prometheus ({@code docs/PERFORMANCE.md}).</p>
 */
@RestController
@RequestMapping("/admin/monitoring")
class LatenciaAdminController {

	/** Teto da janela pedida: acima disso a consulta ao Prometheus não se paga. */
	private static final long JANELA_MAXIMA_MINUTOS = 24 * 60;

	private final LatenciaPorRota latencia;
	private final CurrentUserResolver currentUserResolver;
	private final AdminGuard adminGuard;

	LatenciaAdminController(LatenciaPorRota latencia, CurrentUserResolver currentUserResolver, AdminGuard adminGuard) {
		this.latencia = latencia;
		this.currentUserResolver = currentUserResolver;
		this.adminGuard = adminGuard;
	}

	/**
	 * p50/p95/p99 por rota, da mais lenta para a mais rápida.
	 *
	 * @param rota filtro opcional (contém, sem caixa): `feed`, `users`, `messages`
	 * @param limite quantas rotas devolver (1 a 40)
	 * @param minutos janela pedida; o relatório informa a janela REAL (idade do processo)
	 */
	@GetMapping("/latency")
	LatencyView latency(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam(required = false) String rota, @RequestParam(defaultValue = "20") int limite,
			@RequestParam(defaultValue = "15") long minutos) {
		adminGuard.requireAdmin(currentUserResolver.resolve(sessionToken));
		if (minutos < 1 || minutos > JANELA_MAXIMA_MINUTOS) {
			throw new ApiException(400, "INVALID_ARGUMENT",
				"Janela fora do intervalo aceito (1 a " + JANELA_MAXIMA_MINUTOS + " minutos).");
		}
		if (limite < 1 || limite > LatenciaPorRota.MAX_ROTAS) {
			throw new ApiException(400, "INVALID_ARGUMENT",
				"Limite fora do intervalo aceito (1 a " + LatenciaPorRota.MAX_ROTAS + ").");
		}
		long idadeMinutos = Math.max(0, LatenciaPorRota.janelaDoProcesso().toMinutes());
		return new LatencyView(idadeMinutos, idadeMinutos < minutos, latencia.rotas(rota, limite));
	}

	/**
	 * O relatório.
	 *
	 * @param janelaMinutos desde quando o processo conta (quem pediu N minutos recebe isto, se N for
	 * maior que a idade do pod)
	 * @param janelaCurta o processo é mais novo que a janela pedida; a leitura cobre menos tempo
	 */
	record LatencyView(long janelaMinutos, boolean janelaCurta, List<LatenciaPorRota.RotaDaJanela> rotas) {
	}
}