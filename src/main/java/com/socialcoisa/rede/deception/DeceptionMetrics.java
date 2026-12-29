package com.socialcoisa.rede.deception;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * Publica o agregado de inteligência no Micrometer a cada atualização. Fora do caminho da
 * requisição de propósito: o cálculo percorre os eventos retidos, e a resposta ao decoy não espera
 * por ele. Desligada a camada, não há nada a publicar.
 */
@Component
class DeceptionMetrics {

	private final DeceptionSettings settings;
	private final DeceptionIntel intel;
	private final ObjectProvider<MeterRegistry> meters;

	DeceptionMetrics(DeceptionSettings settings, DeceptionIntel intel, ObjectProvider<MeterRegistry> meters) {
		this.settings = settings;
		this.intel = intel;
		this.meters = meters;
	}

	@Scheduled(fixedDelayString = "${rede.deception.intervalo-metricas-ms:5000}", scheduler = "agendadorManutencao")
	void atualiza() {
		if (!settings.enabled()) {
			return;
		}
		intel.registra(meters.getIfAvailable());
	}
}
