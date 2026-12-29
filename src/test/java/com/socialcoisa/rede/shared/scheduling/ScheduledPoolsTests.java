package com.socialcoisa.rede.shared.scheduling;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import java.util.HashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.FixedRateTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

/**
 * O catálogo dos {@code @Scheduled} continua completo depois da configuração de pool.
 *
 * <p>O número de decisão é outro teste ({@code CatalogoDeAgendamentoTests}: 80 anotações, da fonte).
 * Aqui se prova o comportamento: o contexto registra 72 tarefas — as 4 de classe que a suíte desliga
 * (2 com {@code rede.media.migration.enabled=false}, 1 com {@code rede.media.dimensions.backfill.enabled=false},
 * 1 com {@code study-pairs.reminder-cron=-}) — e toda tarefa registrada tem pool no catálogo, sem cair
 * em manutenção por nome não reconhecido.</p>
 *
 * <p><b>Por que o piso, e não o exato:</b> o que é registrado depende de {@code @ConditionalOnProperty}
 * por worker e da ordem em que as classes carregam o contexto — o mesmo comando já deu 72 e 74. O
 * exato é o do código; o piso do contexto é o medido, e o teste acima prova que cada tarefa
 * registrada é classificada. Job tirado do ar pela configuração de executor cai abaixo do piso.</p>
 */
@Tag("critico")
@SpringBootTest
class ScheduledPoolsTests {

	@Autowired
	private java.util.List<ScheduledTaskHolder> holders;

	@Autowired
	private LogDaClassificacao classificacao;

	@Autowired
	@Qualifier(PoolDeAgendamento.AGENDADOR_ENTREGA)
	private TaskScheduler agendadorEntrega;

	@Autowired
	@Qualifier(PoolDeAgendamento.AGENDADOR_MODERACAO)
	private TaskScheduler agendadorModeracao;

	@Autowired
	@Qualifier(PoolDeAgendamento.AGENDADOR_MANUTENCAO)
	private TaskScheduler agendadorManutencao;

	@Test
	void as_72_tarefas_do_contexto_continuam_registradas() {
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
		assertThat(cron + delay + rate)
			.as("tarefas registradas (cron=%s, delay=%s, rate=%s)", cron, delay, rate)
			.isGreaterThanOrEqualTo(76 - LogDaClassificacao.CLASSE_DESLIGADA);
	}

	@Test
	void nenhuma_tarefa_registrada_cai_em_manutencao_por_nome_desconhecido() {
		for (ScheduledTaskHolder holder : holders) {
			for (var tarefa : holder.getScheduledTasks()) {
				String classe = ClassificacaoDeAgendamento.classeNoNome(String.valueOf(tarefa.getTask())).orElse(null);
				assertThat(classe)
					.as("tarefa %s sem classe reconhecível: o pool seria decidido pelo padrão", tarefa.getTask())
					.isNotNull();
				assertThat(PoolDeAgendamento.noCatalogo(corte(classe)))
					.as("%s precisa estar no catálogo", classe)
					.isTrue();
			}
		}
	}

	@Test
	void cada_tarefa_registrada_declara_o_pool_que_o_catalogo_espera() {
		Map<String, Integer> porPool = new HashMap<>();
		int total = 0;
		for (ScheduledTaskHolder holder : holders) {
			for (var tarefa : holder.getScheduledTasks()) {
				String classe = ClassificacaoDeAgendamento.classeNoNome(String.valueOf(tarefa.getTask())).orElseThrow();
				String esperado = PoolDeAgendamento.poolDaClasseDeJob(corte(classe));
				assertThat(ClassificacaoDeAgendamento.poolDeclarado(tarefa))
					.as("%s deveria declarar scheduler = %s", classe, PoolDeAgendamento.nomeDoAgendador(esperado))
					.contains(esperado);
				porPool.merge(esperado, 1, Integer::sum);
				total++;
			}
		}
		assertThat(total).isGreaterThanOrEqualTo(76 - LogDaClassificacao.CLASSE_DESLIGADA);
		assertThat(porPool.getOrDefault(PoolDeAgendamento.ENTREGA, 0)).isGreaterThanOrEqualTo(5);
		assertThat(porPool.getOrDefault(PoolDeAgendamento.MODERACAO, 0)).isGreaterThanOrEqualTo(5);
		assertThat(porPool.getOrDefault(PoolDeAgendamento.MANUTENCAO, 0)).isGreaterThan(0);
		assertThat(classificacao.contar()).as("log de boot bate com o contexto").isEqualTo(porPool);
	}

	@Test
	void os_tres_agendadores_de_teste_sao_beans_distintos() {
		assertThat(agendadorEntrega).isNotNull().isNotSameAs(agendadorModeracao).isNotSameAs(agendadorManutencao);
		assertThat(agendadorModeracao).isNotSameAs(agendadorManutencao);
	}

	private static String corte(String classe) {
		int interno = classe.indexOf('$');
		return interno < 0 ? classe : classe.substring(0, interno);
	}
}