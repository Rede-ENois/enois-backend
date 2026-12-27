package com.socialcoisa.rede.coin.economy.rbu;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * O painel do RBU e o recibo do usuário leem em {@code @Transactional(readOnly = true)}, mas a
 * revisão automática ({@code auto}) é publicada ali — no MariaDB a escrita na transação somente
 * leitura é recusada ("Cannot execute statement in a READ ONLY transaction"), e o painel e a
 * carteira davam 500 em QA e produção (26/12). A base H2 da suíte não aplica essa regra, por isso
 * o teste simula: a escrita sob a transação de leitura falha, e só a transação própria de escrita
 * (REQUIRES_NEW) consegue gravar.
 */
class RbuStoreTest {

	private static final Instant NOW = Instant.parse("2026-12-26T02:00:00Z");
	private static final RbuValueCalculator.Inputs INPUTS = new RbuValueCalculator.Inputs(1_000_000L, 0L, 1, 1_000L);
	private static final RbuParams PARAMS = new RbuParams(true, 1_000L, 10_000_000L, 365, 10, 50);

	@Test
	void publicaARevisaoAutomaticaNumaTransacaoDeEscritaPropriaMesmoSobLeituraDoPainel() {
		var dataSource = new DriverManagerDataSource("jdbc:h2:mem:rbu_store_readonly;MODE=MySQL", "sa", "");
		PlatformTransactionManager transactionManager = new DataSourceTransactionManager(dataSource);
		var leitura = new TransactionTemplate(transactionManager);
		leitura.setReadOnly(true);
		var jdbc = mock(JdbcTemplate.class);
		when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class)))
			.thenReturn(List.of(RbuPolicy.initial(NOW, RbuPolicy.DEFAULT_MONTHLY_BUDGET_MF)));
		when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(1);
		when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(invocation -> {
			if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
				throw new IllegalStateException(
					"Cannot execute statement in a READ ONLY transaction");
			}
			return 1;
		});

		var store = new RbuStore(jdbc, Clock.fixed(NOW, ZoneOffset.UTC), RbuPolicy.DEFAULT_MONTHLY_BUDGET_MF, 2,
			transactionManager);
		leitura.executeWithoutResult(status -> assertThatCode(
			() -> store.evaluateFor(1, INPUTS, PARAMS, NOW)).doesNotThrowAnyException());
	}

	@Test
	void semGerenciadorDeTransacaoAProvaDaRegraDoBancoContinuaValendo() {
		// O construtor de 4 argumentos (sem gerenciador) mantém o comportamento antigo: a escrita
		// roda na transação do chamador — e sob leitura o banco recusa. É a regra que o teste acima
		// prova que deixou de valer quando há gerenciador.
		var dataSource = new DriverManagerDataSource("jdbc:h2:mem:rbu_store_legacy_readonly;MODE=MySQL", "sa", "");
		PlatformTransactionManager transactionManager = new DataSourceTransactionManager(dataSource);
		var leitura = new TransactionTemplate(transactionManager);
		leitura.setReadOnly(true);
		var jdbc = mock(JdbcTemplate.class);
		when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(0);
		when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(invocation -> {
			if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
				throw new IllegalStateException("Cannot execute statement in a READ ONLY transaction");
			}
			return 1;
		});
		var store = new RbuStore(jdbc, Clock.fixed(NOW, ZoneOffset.UTC), RbuPolicy.DEFAULT_MONTHLY_BUDGET_MF, 2);
		assertThatThrownBy(
			() -> leitura.executeWithoutResult(status -> store.ensureInitial(NOW)))
			.hasMessageContaining("READ ONLY");
	}

	@Test
	void semeiaARevisaoInicialNumaTransacaoDeEscritaPropriaMesmoSobLeituraDoHistorico() {
		var dataSource = new DriverManagerDataSource("jdbc:h2:mem:rbu_store_initial_readonly;MODE=MySQL", "sa", "");
		PlatformTransactionManager transactionManager = new DataSourceTransactionManager(dataSource);
		var leitura = new TransactionTemplate(transactionManager);
		leitura.setReadOnly(true);
		var jdbc = mock(JdbcTemplate.class);
		when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(0);
		when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(invocation -> {
			if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
				throw new IllegalStateException(
					"Cannot execute statement in a READ ONLY transaction");
			}
			return 1;
		});

		var store = new RbuStore(jdbc, Clock.fixed(NOW, ZoneOffset.UTC), RbuPolicy.DEFAULT_MONTHLY_BUDGET_MF, 2,
			transactionManager);
		leitura.executeWithoutResult(status -> assertThatCode(() -> store.ensureInitial(NOW))
			.doesNotThrowAnyException());
	}
}
