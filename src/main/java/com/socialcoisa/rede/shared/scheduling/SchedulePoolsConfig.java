package com.socialcoisa.rede.shared.scheduling;

import org.springframework.boot.autoconfigure.task.TaskSchedulingProperties;
import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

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
public class SchedulePoolsConfig {

	/** Executor da manutenção: retenção, sincronização, importação, cálculo. */
	@Bean
	ThreadPoolTaskScheduler agendadorManutencao(ThreadPoolTaskSchedulerBuilder builder,
			TaskSchedulingProperties properties) {
		return builder.threadNamePrefix(properties.getThreadNamePrefix() + PoolDeAgendamento.MANUTENCAO + "-")
			.poolSize(Math.max(1, properties.getPool().getSize()))
			.build();
	}
}
