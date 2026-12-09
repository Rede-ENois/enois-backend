package com.socialcoisa.rede.coin.economy.rpa;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Map;

import org.junit.jupiter.api.Test;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.ObjectMapper;

/**
 * A semeadura dos parâmetros iniciais grava numa transação de ESCRITA própria.
 *
 * <p>O banco da suíte (H2) aceita INSERT dentro de transação marcada só leitura; MariaDB, que é
 * o banco de produção, recusa ("Connection is read-only", visto no painel em 09/12). O
 * {@link JdbcTemplate} aqui simula a regra do banco: escrita sob a transação somente leitura do
 * painel falha, e só a transação aninhada de escrita consegue gravar.</p>
 */
class RpaStoreTest {

	@Test
	void gravaOsParametrosIniciaisNumaTransacaoDeEscritaPropriaMesmoSobLeituraDoPainel() {
		var dataSource = new DriverManagerDataSource("jdbc:h2:mem:rpa_store_readonly;MODE=MySQL", "sa", "");
		PlatformTransactionManager transactionManager = new DataSourceTransactionManager(dataSource);
		var leitura = new TransactionTemplate(transactionManager);
		leitura.setReadOnly(true);
		var jdbc = mock(JdbcTemplate.class);
		when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(0);
		when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(invocation -> {
			if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
				throw new IllegalStateException(
					"Connection is read-only. Queries leading to data modification are not allowed");
			}
			return 1;
		});
		when(jdbc.queryForMap(anyString())).thenReturn(Map.of("name", "rpa_params"));

		var store = new RpaStore(jdbc, new ObjectMapper(), transactionManager);
		leitura.executeWithoutResult(status -> assertThatCode(store::settingsRow).doesNotThrowAnyException());
	}
}