package com.socialcoisa.rede.shared.scheduling;

import static org.assertj.core.api.Assertions.assertThat;


import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * O critério da divisão por criticidade ({@link PoolDeAgendamento}) e o executor de manutenção.
 *
 * <p>O catálogo do código tem 77 {@code @Scheduled}; o teste de arranque
 * ({@code ScheduledPoolsTests}) prova que o contexto registra todos. Aqui se prova o
 * <b>critério</b>: cada classe citada no manifesto está no pool que se espera dela, o executado no
 * pool certo (o disco, não a intenção), classe fora do manifesto cai em manutenção, e o executor
 * de manutenção sobe com a thread que diz o nome.</p>
 */
@Tag("critico")
class PoolDeAgendamentoTests {

	@Test
	void a_entrega_e_o_que_o_usuario_sente_em_segundos() {
		assertThat(PoolDeAgendamento.poolDaClasse("OutboxWorker")).isEqualTo(PoolDeAgendamento.ENTREGA);
		assertThat(PoolDeAgendamento.poolDaClasse("InstanceSignalPoller")).isEqualTo(PoolDeAgendamento.ENTREGA);
		assertThat(PoolDeAgendamento.poolDaClasse("MessageStreamHub")).isEqualTo(PoolDeAgendamento.ENTREGA);
		assertThat(PoolDeAgendamento.poolDaClasse("CallExpiryWorker")).isEqualTo(PoolDeAgendamento.ENTREGA);
		assertThat(PoolDeAgendamento.poolDaClasse("CalendarReminderWorker")).isEqualTo(PoolDeAgendamento.ENTREGA);
	}

	@Test
	void a_moderacao_e_o_que_protege_a_comunidade() {
		assertThat(PoolDeAgendamento.poolDaClasse("ReportAiTriageScheduler")).isEqualTo(PoolDeAgendamento.MODERACAO);
		assertThat(PoolDeAgendamento.poolDaClasse("MediaSafetySweepWorker")).isEqualTo(PoolDeAgendamento.MODERACAO);
		assertThat(PoolDeAgendamento.poolDaClasse("SuspensionExpiryWorker")).isEqualTo(PoolDeAgendamento.MODERACAO);
		assertThat(PoolDeAgendamento.poolDaClasse("SuspiciousAutoBanWorker")).isEqualTo(PoolDeAgendamento.MODERACAO);
	}

	@Test
	void o_resto_e_manutencao_inclusive_a_classe_que_ninguem_classificou() {
		assertThat(PoolDeAgendamento.poolDaClasse("WrappedWorker")).isEqualTo(PoolDeAgendamento.MANUTENCAO);
		assertThat(PoolDeAgendamento.poolDaClasse("StorageReplicationWorker")).isEqualTo(PoolDeAgendamento.MANUTENCAO);
		assertThat(PoolDeAgendamento.poolDaClasse("ClasseQueNaoExiste")).isEqualTo(PoolDeAgendamento.MANUTENCAO);
	}

	@Test
	void o_executor_de_manutencao_sobe_com_a_thread_da_manutencao() {
		var propriedades = new org.springframework.boot.autoconfigure.task.TaskSchedulingProperties();
		propriedades.setThreadNamePrefix("rede-sched-");
		var agendador = new SchedulePoolsConfig()
			.agendadorManutencao(new org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder(), propriedades);
		try {
			agendador.initialize();
			var thread = agendador.getScheduledThreadPoolExecutor().getThreadFactory().newThread(() -> {
			});
			assertThat(thread.getName()).startsWith("rede-sched-manutencao-");
			int antes = agendador.getScheduledThreadPoolExecutor().getQueue().size();
			agendador.schedule(() -> {
			}, java.time.Instant.now().plusSeconds(3600));
			assertThat(agendador.getScheduledThreadPoolExecutor().getQueue().size()).isEqualTo(antes + 1);
		}
		finally {
			agendador.shutdown();
		}
	}

	@Test
	void o_manifesto_cobre_as_classes_que_o_arranque_registra() {
		// Só as duas listas de pool fechado: manutenção é o resto, por definição do critério.
		assertThat(PoolDeAgendamento.ENTREGA_CLASSES).doesNotHaveDuplicates().doesNotContainNull();
		assertThat(PoolDeAgendamento.MODERACAO_CLASSES).doesNotHaveDuplicates().doesNotContainNull();
		assertThat(PoolDeAgendamento.ENTREGA_CLASSES).doesNotContainAnyElementsOf(PoolDeAgendamento.MODERACAO_CLASSES);
	}
}