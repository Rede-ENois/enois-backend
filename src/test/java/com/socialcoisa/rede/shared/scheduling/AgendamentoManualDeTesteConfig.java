package com.socialcoisa.rede.shared.scheduling;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.support.NoOpTaskScheduler;

/** O classpath de teste registra tarefas, mas os cenarios disparam os workers explicitamente. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "spring.task.scheduling.enabled", havingValue = "false")
class AgendamentoManualDeTesteConfig {

	/**
	 * O agendador do cenário é o NoOp: os testes disparam os workers na mão. {@code @Primary} porque a
	 * produção declara outro {@code TaskScheduler} (o pool de manutenção): sem a marca, a injeção por
	 * tipo fica ambígua e o cenário nem sobe.
	 */
	@Bean
	@Primary
	TaskScheduler taskScheduler() {
		return new NoOpTaskScheduler();
	}

	/** Os três pools também viram NoOp no contexto de teste, pelo nome que os @Scheduled pedem. */
	@Bean(name = PoolDeAgendamento.AGENDADOR_ENTREGA)
	TaskScheduler agendadorEntrega() {
		return new NoOpTaskScheduler();
	}

	@Bean(name = PoolDeAgendamento.AGENDADOR_MODERACAO)
	TaskScheduler agendadorModeracao() {
		return new NoOpTaskScheduler();
	}

	@Bean(name = PoolDeAgendamento.AGENDADOR_MANUTENCAO)
	TaskScheduler agendadorManutencao() {
		return new NoOpTaskScheduler();
	}
}
