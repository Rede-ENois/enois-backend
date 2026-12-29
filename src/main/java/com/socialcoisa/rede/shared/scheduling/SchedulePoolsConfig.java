package com.socialcoisa.rede.shared.scheduling;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.task.TaskSchedulingProperties;
import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;

/**
 * Os três agendadores por criticidade (entrega, moderação e manutenção).
 *
 * <p>Cada pool nasce com {@code spring.task.scheduling.pool.size} threads e prefixo próprio; os
 * {@code @Scheduled} declaram o bean do seu pool pelo nome ({@link PoolDeAgendamento}). A
 * classificação e o catálogo ficam em {@link ClassificacaoDeAgendamento} e
 * {@link PoolDeAgendamento}.</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "spring.task.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulePoolsConfig {

	/**
	 * Os três executores por criticidade. Cada um tem o tamanho configurado em
	 * {@code spring.task.scheduling.pool.size} — a soma cresce, nenhum pool perde threads — e um
	 * prefixo próprio para a thread aparecer no log como o pool que a segurou.
	 */
	@Bean(name = PoolDeAgendamento.AGENDADOR_ENTREGA)
	TaskScheduler agendadorEntrega(ThreadPoolTaskSchedulerBuilder builder, TaskSchedulingProperties properties) {
		return pool(builder, properties, PoolDeAgendamento.ENTREGA);
	}

	@Bean(name = PoolDeAgendamento.AGENDADOR_MODERACAO)
	TaskScheduler agendadorModeracao(ThreadPoolTaskSchedulerBuilder builder, TaskSchedulingProperties properties) {
		return pool(builder, properties, PoolDeAgendamento.MODERACAO);
	}

	@Bean(name = PoolDeAgendamento.AGENDADOR_MANUTENCAO)
	TaskScheduler agendadorManutencao(ThreadPoolTaskSchedulerBuilder builder, TaskSchedulingProperties properties) {
		return pool(builder, properties, PoolDeAgendamento.MANUTENCAO);
	}

	private static TaskScheduler pool(ThreadPoolTaskSchedulerBuilder builder, TaskSchedulingProperties properties,
			String pool) {
		return builder.threadNamePrefix(properties.getThreadNamePrefix() + pool + "-")
			.poolSize(Math.max(1, properties.getPool().getSize()))
			.build();
	}
}
