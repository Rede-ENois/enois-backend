package com.socialcoisa.rede.shared.observability;

import java.util.ArrayList;
import java.util.List;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.config.MeterFilter;

/**
 * Instrumentação de latência por rota do pod.
 *
 * <p>O normalizador de `uri` ({@link UriNormalizadaMeterFilter}) precisa rodar <b>antes</b> do teto
 * de tags do Boot (`management.metrics.web.server.max-uri-tags`). Um {@code @Bean MeterFilter}
 * entra depois desse teto; por isso o normalizador é instalado pelo próprio registry aqui, e os
 * filtros que o código já declara como bean são reaplicados em seguida, na ordem em que estavam.
 * Com isso a decisão de descartar série continua acontecendo — só que depois de o id virar rota.</p>
 *
 * <p>Nada muda no que é medido: mesmo timer, mesmo histograma, mesma série — só o valor do rótulo.
 * Nenhum endpoint novo de métrica é exposto; a leitura é a rota de admin
 * ({@code GET /admin/monitoring/latency}).</p>
 */
@Configuration(proxyBeanMethods = false)
public class ObservabilidadeConfig {

	@Bean
	LatenciaPorRota latenciaPorRota(MeterRegistry registry,
			org.springframework.beans.factory.ObjectProvider<MeterFilter> filtros) {
		List<MeterFilter> declarados = filtros.orderedStream().toList();
		registry.config().meterFilter(new UriNormalizadaMeterFilter());
		List<MeterFilter> reaplicados = new ArrayList<>();
		for (MeterFilter filtro : declarados) {
			if (!(filtro instanceof UriNormalizadaMeterFilter)) {
				reaplicados.add(filtro);
			}
		}
		reaplicados.forEach(registry.config()::meterFilter);
		return new LatenciaPorRota(registry);
	}
}