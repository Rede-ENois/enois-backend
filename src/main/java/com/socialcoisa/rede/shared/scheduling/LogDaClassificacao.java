package com.socialcoisa.rede.shared.scheduling;

import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.stereotype.Component;

/**
 * No boot, registra no log quantas tarefas agendadas caem em cada pool.
 *
 * <p>Não agenda nada: os jobs continuam nos beans deles, com a mesma programação, e o executor por
 * pool é a etapa seguinte (critério em {@link PoolDeAgendamento}, decisão em
 * {@code docs/PERFORMANCE.md}). O que este componente garante é que o critério aparece no comportamento
 * real do contexto — tarefa sem classe reconhecível cai em manutenção e isso fica visível no log, em
 * vez de ser descoberto quando o pool de entrega atrasar.</p>
 */
@Component
public class LogDaClassificacao {

	private static final Logger LOG = LoggerFactory.getLogger(LogDaClassificacao.class);

	/**
	 * Quantas tarefas o contexto não registra quando nem todas as classes estão ligadas. No contexto
	 * de teste de hoje ficam de fora as de `rede.media.migration.enabled=false` (2), a de
	 * `rede.media.dimensions.backfill.enabled=false` (1) e a de `study-pairs.reminder-cron=-` (1).
	 */
	static final int CLASSE_DESLIGADA = 4;

	private final java.util.List<ScheduledTaskHolder> holders;

	public LogDaClassificacao(java.util.List<ScheduledTaskHolder> holders) {
		this.holders = holders;
	}

	@EventListener(ApplicationReadyEvent.class)
	void publicar() {
		Map<String, Integer> porPool = contar();
		LOG.info("agendamento por criticidade: {}", porPool);
	}

	/** Quantas tarefas o contexto registrou (o denominador da classificação). */
	int contarTarefas() {
		int total = 0;
		for (ScheduledTaskHolder holder : holders) {
			total += holder.getScheduledTasks().size();
		}
		return total;
	}

	Map<String, Integer> contar() {
		Map<String, Integer> porPool = new java.util.HashMap<>();
		for (ScheduledTaskHolder holder : holders) {
			for (var tarefa : holder.getScheduledTasks()) {
				String pool = ClassificacaoDeAgendamento.poolDe(tarefa);
				porPool.merge(pool, 1, Integer::sum);
			}
		}
		return porPool;
	}
}
