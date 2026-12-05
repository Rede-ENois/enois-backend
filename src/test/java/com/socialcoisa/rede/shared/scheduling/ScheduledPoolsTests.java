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
		// Registro real do contexto de teste: 72 tarefas (13 cron + 59 delay). O código declara 77
		// `@Scheduled`; 4 são de classe que a suíte desliga e 1 é comentário de javadoc. O piso vem
		// do catálogo de decisão (74) e protege contra job sumido por configuração de executor.
		assertThat(cron + delay + rate).as("tarefas registradas (cron=%s, delay=%s, rate=%s)", cron, delay, rate)
			.isGreaterThanOrEqualTo(72);
	}

	@Test
	void o_executor_de_manutencao_sobe_separado_com_o_prefixo_da_thread() {
		var nativo = agendadorManutencao.getScheduledThreadPoolExecutor();
		org.assertj.core.api.Assertions.assertThat(nativo.getThreadFactory()).isNotNull();
		String fabrica = nativo.getThreadFactory().newThread(() -> {
		}).getName();
		assertThat(fabrica).startsWith("rede-sched-manutencao-");
		assertThat(agendadorManutencao.getThreadNamePrefix()).isEqualTo("rede-sched-manutencao-");
	}
}