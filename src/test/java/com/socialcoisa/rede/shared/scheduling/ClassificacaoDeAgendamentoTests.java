package com.socialcoisa.rede.shared.scheduling;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.FixedRateTask;
import org.springframework.scheduling.config.Task;

import com.socialcoisa.rede.shared.scheduling.PoolDeAgendamento;

/**
 * A classificação concreta de uma tarefa pronta: método executado, folha de classe e pool.
 *
 * <p>É o que a etapa seguinte (executor por pool) consulta. O teste fixa as três decisões: a classe
 * vem do método executado, o que não casa cai em manutenção — o critério fecha no lado que não
 * promete pressa — e tarefa de qualquer tipo (cron, delay, rate) tem pool.</p>
 */
@Tag("critico")
class ClassificacaoDeAgendamentoTests {

	private static final Runnable OUTBOX = () -> {
	};

	@Test
	void a_classe_vem_do_metodo_executado() {
		assertThat(ClassificacaoDeAgendamento.classeNoNome(
			"com.socialcoisa.rede.shared.outbox.OutboxWorker.processPendingEvents")).hasValue("OutboxWorker");
		assertThat(ClassificacaoDeAgendamento.classeNoNome(
			"com.socialcoisa.rede.moderation.ai.ReportAiTriageScheduler.triagePending"))
			.hasValue("ReportAiTriageScheduler");
		assertThat(ClassificacaoDeAgendamento.classeNoNome(
			"com.socialcoisa.rede.network.application.NodeUptimeService$RetentionWorker.run"))
			.hasValue("NodeUptimeService$RetentionWorker");
	}

	@Test
	void sem_nome_de_metodo_reconhecivel_nao_ha_classe() {
		assertThat(ClassificacaoDeAgendamento.classeNoNome("run")).isEmpty();
		assertThat(ClassificacaoDeAgendamento.classeNoNome(null)).isEmpty();
		assertThat(ClassificacaoDeAgendamento.classeNoNome("")).isEmpty();
	}

	@Test
	void cada_tipo_de_agendamento_cai_no_pool_da_classe() {
		assertThat(ClassificacaoDeAgendamento.poolDe(tarefa("OutboxWorker", "processPendingEvents",
			new FixedDelayTask(OUTBOX, java.time.Duration.ofSeconds(5), java.time.Duration.ZERO))))
			.isEqualTo(PoolDeAgendamento.ENTREGA);
		assertThat(ClassificacaoDeAgendamento.poolDe(tarefa("ReportAiTriageScheduler", "triagePending",
			new FixedRateTask(OUTBOX, java.time.Duration.ofSeconds(60), java.time.Duration.ofSeconds(30)))))
			.isEqualTo(PoolDeAgendamento.MODERACAO);
		assertThat(ClassificacaoDeAgendamento.poolDe(tarefa("WrappedWorker", "passo",
			new CronTask(OUTBOX, "0 0 3 * * *"))))
			.isEqualTo(PoolDeAgendamento.MANUTENCAO);
	}

	@Test
	void tarefa_lambda_sem_descricao_cai_em_manutencao() {
		var lambda = new FixedDelayTask(OUTBOX, java.time.Duration.ofSeconds(5), java.time.Duration.ZERO);
		assertThat(ClassificacaoDeAgendamento.poolDe(lambda)).isEqualTo(PoolDeAgendamento.MANUTENCAO);
	}

	@Test
	void a_descricao_que_casa_e_o_metodo_do_bean_e_nunca_o_agendador() {
		Optional<String> classe = ClassificacaoDeAgendamento.classeNoNome(
			"com.socialcoisa.rede.moderation.application.SuspensionExpiryWorker.expireSuspensions");
		assertThat(classe).hasValue("SuspensionExpiryWorker");
		assertThat(PoolDeAgendamento.poolDaClasse(classe.orElse(""))).isEqualTo(PoolDeAgendamento.MODERACAO);
	}

	/**
	 * A tarefa cuja descrição é o nome `pacote.Classe.metodo` que o agendador do Spring expõe para um
	 * método de bean — construída à mão para o teste não depender do contexto.
	 */
	private static Task tarefa(String classe, String metodo, Task modelo) {
		String nome = "com.socialcoisa.rede.modulo.application." + classe + "." + metodo;
		Runnable executavel = new Runnable() {
			@Override
			public void run() {
				// O teste olha a descrição, não executa.
			}

			@Override
			public String toString() {
				return nome;
			}
		};
		return switch (modelo) {
			case FixedDelayTask delay -> new FixedDelayTask(executavel, delay.getIntervalDuration(),
				delay.getInitialDelayDuration());
			case FixedRateTask rate -> new FixedRateTask(executavel, rate.getIntervalDuration(),
				rate.getInitialDelayDuration());
			case CronTask cron -> new CronTask(executavel, cron.getExpression());
			default -> modelo;
		};
	}
}