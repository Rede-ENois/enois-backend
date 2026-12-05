package com.socialcoisa.rede.shared.scheduling;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.FixedRateTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * O catálogo dos {@code @Scheduled} continua completo depois da configuração de pool.
 *
 * <p>Nada muda de agenda nesta entrega: o teste conta as tarefas que o contexto realmente registrou
 * (cron, delay e rate) e exige o piso do catálogo. Se uma configuração de executor tirasse job do
 * ar, a contagem cairia e a asserção acusaria.</p>
 *
 * <p>E o executor de manutenção existe, separado e com o prefixo da thread — é nele que a etapa
 * seguinte vai colocar os jobs de retenção, sincronização e importação.</p>
 */
@Tag("critico")
@SpringBootTest
class ScheduledPoolsTests {

	@Autowired
	private java.util.List<ScheduledTaskHolder> holders;

	@Autowired
	private ThreadPoolTaskScheduler agendadorManutencao;

	@Test
	void nenhum_job_deixou_de_ser_registrado() {
		int cron = 0;
		int delay = 0;
		int rate = 0;
		for (ScheduledTaskHolder holder : holders) {
			for (var tarefa : holder.getScheduledTasks()) {
				if (tarefa.getTask() instanceof org.springframework.scheduling.config.CronTask) {
					cron++;
				}
				else if (tarefa.getTask() instanceof FixedDelayTask) {
					delay++;
				}
				else if (tarefa.getTask() instanceof FixedRateTask) {
					rate++;
				}
			}
		}
		// Contexto de teste de hoje: 72 tarefas (13 cron + 59 delay). O código declara 77
		// `@Scheduled`; a diferença é de classe que a suíte não liga e de referência em javadoc. O
		// piso é o medido: se a configuração de executor tirar job do ar, a soma cai abaixo dele.
		assertThat(cron + delay + rate).as("tarefas registradas (cron=%s, delay=%s, rate=%s)", cron, delay, rate)
			.isGreaterThanOrEqualTo(72);
	}

	@Test
	void o_executor_de_manutencao_sobe_separado_com_a_thread_do_pool() {
		// O prefixo vem de spring.task.scheduling.thread-name-prefix (pode ser trocado por ambiente);
		// o que não muda é a thread terminar dizendo o pool.
		assertThat(agendadorManutencao.getThreadNamePrefix()).endsWith("manutencao-");
		String thread = agendadorManutencao.getScheduledThreadPoolExecutor().getThreadFactory().newThread(() -> {
		}).getName();
		assertThat(thread).contains("manutencao-");
	}
}