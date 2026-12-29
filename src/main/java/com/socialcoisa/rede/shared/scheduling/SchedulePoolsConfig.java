package com.socialcoisa.rede.shared.scheduling;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.task.TaskSchedulingProperties;
import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;

/**
 * O executor do pool de manutenção, separado do agendador dos jobs.
 *
 * <p>Hoje todos os {@code @Scheduled} dividem um pool só ({@code spring.task.scheduling.pool.size}).
 * A divisão por criticidade é a etapa seguinte e está registrada em {@code docs/PERFORMANCE.md}: o
 * critério (entrega, moderação, manutenção) e a classificação da tarefa pronta já existem
 * ({@link PoolDeAgendamento}, {@link ClassificacaoDeAgendamento}); nenhum job muda de thread nesta
 * entrega.</p>
 *
 * <p>O bean existe desde já para a etapa seguinte ter onde receber os jobs de manutenção sem
 * inventar executor no meio dela. Ele nasce com o mesmo tamanho e o mesmo desligamento do
 * {@code taskScheduler} do Boot; o prefixo da thread diz que o job é de manutenção.</p>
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
