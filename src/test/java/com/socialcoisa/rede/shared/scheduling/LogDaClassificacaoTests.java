package com.socialcoisa.rede.shared.scheduling;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * O critério por criticidade sobre o contexto real: cada tarefa registrada ganha um pool.
 *
 * <p>Difere do teste de contagem: ali se prova que nenhuma tarefa saiu do ar; aqui, que a
 * classificação percorre o contexto e atribui cada tarefa a um pool do catálogo (nenhuma sobra por
 * nome não reconhecido). O número de decisão é o da fonte ({@code CatalogoDeAgendamentoTests}: 15 +
 * 10 + 51); este só exige que as três casas existam de verdade no contexto de teste.</p>
 */
@Tag("critico")
@SpringBootTest
class LogDaClassificacaoTests {

	@Autowired
	private LogDaClassificacao classificacao;

	@Test
	void as_tarefas_do_contexto_tem_pool_e_o_total_bate() {
		var porPool = classificacao.contar();
		int total = porPool.values().stream().mapToInt(Integer::intValue).sum();
		assertThat(total).isEqualTo(classificacao.contarTarefas());
		assertThat(porPool.getOrDefault(PoolDeAgendamento.ENTREGA, 0)).as("jobs de entrega no contexto")
			.isGreaterThanOrEqualTo(5);
		assertThat(porPool.getOrDefault(PoolDeAgendamento.MODERACAO, 0)).as("jobs de moderacao no contexto")
			.isGreaterThanOrEqualTo(5);
		assertThat(porPool.getOrDefault(PoolDeAgendamento.MANUTENCAO, 0)).as("jobs de manutencao no contexto")
			.isGreaterThan(0);
	}
}