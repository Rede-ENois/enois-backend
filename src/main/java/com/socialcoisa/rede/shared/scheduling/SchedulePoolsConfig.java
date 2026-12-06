package com.socialcoisa.rede.shared.scheduling;

import org.springframework.boot.autoconfigure.task.TaskSchedulingProperties;
import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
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

	/**
	 * O executor da manutenção: retenção, sincronização, importação, cálculo.
	 */
	// O bean de executor NÃO é o agendador do contexto: o Boot agenda pelo TaskScheduler dele (e a
	// suíte troca esse pelo NoOp para os cenários dispararem na mão). Só por ser um
	// ThreadPoolTaskScheduler ele virava SEGUNDO TaskScheduler e qualquer injeção por tipo (inclusive
	// a do próprio Spring) ficava ambígua — com o @Primary anterior, a suíte deixava de receber o NoOp
	// que pediu. Declarado pelo TIPO DE INTERFACE `TaskScheduler`, ele segue sendo um agendador entre
	// os dois; o nome de bean "taskScheduler" é reservado ao Boot. O executor da manutenção é
	// acessado por nome e por `AsyncTaskExecutor`, nunca por tipo TaskScheduler.
	@Bean
	TaskScheduler agendadorManutencao(ThreadPoolTaskSchedulerBuilder builder,
			TaskSchedulingProperties properties) {
		return builder.threadNamePrefix(properties.getThreadNamePrefix() + PoolDeAgendamento.MANUTENCAO + "-")
			.poolSize(Math.max(1, properties.getPool().getSize()))
			.build();
	}
}
