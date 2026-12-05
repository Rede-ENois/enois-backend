package com.socialcoisa.rede.shared.scheduling;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * O critério por criticidade aparece sobre o contexto real: as tarefas que o Spring registrou têm
 * pool, e os três pools têm jobs de verdade.
 *
 * <p>Difere do teste de contagem: ali se prova que nenhum job saiu do ar; aqui se prova que a
 * classificação percorre o contexto e atribui cada tarefa a um pool — inclusive as que o critério não
 * reconhece, que caem em manutenção.</p>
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
		assertThat(porPool.getOrDefault(PoolDeAgendamento.ENTREGA, 0)).as("jobs de entrega")
			.isGreaterThanOrEqualTo(5);
		assertThat(porPool.getOrDefault(PoolDeAgendamento.MODERACAO, 0)).as("jobs de moderacao")
			.isGreaterThanOrEqualTo(5);
		assertThat(porPool.getOrDefault(PoolDeAgendamento.MANUTENCAO, 0)).as("jobs de manutencao")
			.isGreaterThan(0);
	}
}
