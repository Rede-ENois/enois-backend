package com.socialcoisa.rede.shared.scheduling;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.shared.scheduling.PoolDeAgendamento;

/**
 * O critério da divisão por criticidade ({@link PoolDeAgendamento}) aplicado às classes de hoje.
 *
 * <p>O catálogo inteiro (76 anotações, 15/10/51) é provado por {@code CatalogoDeAgendamentoTests},
 * que lê a fonte. Aqui ficam as decisões de leitura:</p>
 * <ul>
 * <li>o que o usuário sente em segundos está na entrega;</li>
 * <li>o que protege a comunidade está na moderação;</li>
 * <li>o resto — e a classe que ninguém classificou — é manutenção;</li>
 * <li>classe interna do job não muda o pool (o corte do `$`).</li>
 * </ul>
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
	void a_classe_interna_do_job_conta_no_pool_da_classe_externa() {
		assertThat(PoolDeAgendamento.poolDaClasseDeJob("NodeUptimeService$RetentionWorker"))
			.isEqualTo(PoolDeAgendamento.MANUTENCAO);
		assertThat(PoolDeAgendamento.poolDaClasseDeJob("OutboxWorker$Agendador")).isEqualTo(PoolDeAgendamento.ENTREGA);
		assertThat(PoolDeAgendamento.poolDaClasseDeJob(null)).isEqualTo(PoolDeAgendamento.MANUTENCAO);
	}

	@Test
	void o_manifesto_cobre_as_classes_que_o_arranque_registra() {
		// Manutenção é explícita também: uma classe nova exige decisão, não herda o silêncio.
		assertThat(PoolDeAgendamento.ENTREGA_CLASSES).doesNotHaveDuplicates().doesNotContainNull();
		assertThat(PoolDeAgendamento.MODERACAO_CLASSES).doesNotHaveDuplicates().doesNotContainNull();
		assertThat(PoolDeAgendamento.MANUTENCAO_CLASSES).doesNotHaveDuplicates().doesNotContainNull();
		assertThat(PoolDeAgendamento.ENTREGA_CLASSES).doesNotContainAnyElementsOf(PoolDeAgendamento.MODERACAO_CLASSES);
		assertThat(PoolDeAgendamento.ENTREGA_CLASSES).doesNotContainAnyElementsOf(PoolDeAgendamento.MANUTENCAO_CLASSES);
		assertThat(PoolDeAgendamento.MODERACAO_CLASSES).doesNotContainAnyElementsOf(PoolDeAgendamento.MANUTENCAO_CLASSES);
	}

	@Test
	void os_tres_executores_sobem_com_a_thread_do_proprio_pool() {
		var propriedades = new org.springframework.boot.autoconfigure.task.TaskSchedulingProperties();
		propriedades.setThreadNamePrefix("rede-sched-");
		propriedades.getPool().setSize(3);
		var config = new SchedulePoolsConfig();
		var builder = new org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder();
		var agendadores = java.util.Map.of(
			PoolDeAgendamento.ENTREGA, (org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler) config
				.agendadorEntrega(builder, propriedades),
			PoolDeAgendamento.MODERACAO, (org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler) config
				.agendadorModeracao(builder, propriedades),
			PoolDeAgendamento.MANUTENCAO, (org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler) config
				.agendadorManutencao(builder, propriedades));
		try {
			for (var entrada : agendadores.entrySet()) {
				var agendador = entrada.getValue();
				agendador.initialize();
				var thread = agendador.getScheduledThreadPoolExecutor().getThreadFactory().newThread(() -> {
				});
				assertThat(thread.getName()).startsWith("rede-sched-" + entrada.getKey() + "-");
				assertThat(agendador.getScheduledThreadPoolExecutor().getCorePoolSize()).isEqualTo(3);
				int antes = agendador.getScheduledThreadPoolExecutor().getQueue().size();
				agendador.schedule(() -> {
				}, java.time.Instant.now().plusSeconds(3600));
				assertThat(agendador.getScheduledThreadPoolExecutor().getQueue().size()).isEqualTo(antes + 1);
			}
		}
		finally {
			agendadores.values().forEach(org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler::shutdown);
		}
	}
}