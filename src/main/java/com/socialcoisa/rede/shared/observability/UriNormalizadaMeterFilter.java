package com.socialcoisa.rede.shared.observability;

import java.util.List;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.config.MeterFilter;

/**
 * Fecha o rótulo `uri` das métricas {@code http.server.requests} numa forma normalizada.
 *
 * <p>O Spring Boot já instala um teto de valores distintos para `uri`
 * (`management.metrics.web.server.max-uri-tags`, 100). O teto é último recurso e tem custo: ele
 * recusa a série excedente, e o p95/p99 daquela rota desaparece do gráfico. Este filtro chega
 * antes, no ato de criar o medidor: o valor passa por {@link RotaNormalizada}, que devolve o
 * template do handler intacto e reduz caminho sem template (recusado antes do MVC) à forma
 * conhecida — caminho fora da lista vira {@code /outra}, nunca um id. O número de séries passa a
 * ser limitado pelo tamanho da lista, e não pelo tráfego.</p>
 *
 * <p>Métrica de negócio (outbox, recursos) não tem o nome HTTP e passa sem mudança.</p>
 */
public final class UriNormalizadaMeterFilter implements MeterFilter {

	@Override
	public Meter.Id map(Meter.Id id) {
		if (!RotaNormalizada.METRICA_HTTP.equals(id.getName())) {
			return id;
		}
		String uri = id.getTag(RotaNormalizada.TAG_URI);
		if (uri == null) {
			return id;
		}
		String normalizada = RotaNormalizada.de(uri);
		if (normalizada.equals(uri)) {
			return id;
		}
		List<Tag> tags = id.getTags()
			.stream()
			.map(tag -> RotaNormalizada.TAG_URI.equals(tag.getKey()) ? Tag.of(RotaNormalizada.TAG_URI, normalizada)
					: tag)
			.toList();
		return id.replaceTags(Tags.of(tags));
	}
}