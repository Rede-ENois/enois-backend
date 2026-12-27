package com.socialcoisa.rede.identity.adapters.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import com.socialcoisa.rede.identity.domain.ReleasePolicy;

/**
 * O teto diario da fila quando a linha configurada no banco ainda carrega o 30 legado da V393.
 *
 * <p>O ambiente (QA 100, producao 1000) so entra quando a linha nunca foi editada no painel: o
 * update condicional troca o 30 pelo teto do ambiente uma vez e qualquer outro valor fica como a
 * administracao deixou.</p>
 */
class ReleaseJdbcAdapterTests {

	private static final Instant AGORA = Instant.parse("2026-12-25T12:00:00Z");

	@Test
	void linhaLegadaComTetoTrintaSobeParaOTetoDoAmbiente() {
		Linha linha = new Linha(30);
		JdbcTemplate jdbc = mock(JdbcTemplate.class);
		when(jdbc.query(anyString(), any(RowMapper.class), eq("default"))).thenAnswer(inv -> List.of(linha.atual()));
		when(jdbc.update(anyString(), eq(100), any(Timestamp.class), eq("default"), eq(30))).thenAnswer(inv -> {
			linha.trocarTeto(inv.getArgument(1));
			return 1;
		});

		ReleasePolicy lida = new ReleaseJdbcAdapter(jdbc, 100).policy(AGORA);

		assertThat(lida.dailyLimit()).isEqualTo(100);
		verify(jdbc).update(anyString(), eq(100), any(Timestamp.class), eq("default"), eq(30));
	}

	@Test
	void linhaEditadaPeloPainelNaoESobrescritaPeloAmbiente() {
		JdbcTemplate jdbc = mock(JdbcTemplate.class);
		when(jdbc.query(anyString(), any(RowMapper.class), eq("default"))).thenReturn(List.of(policy(250)));
		// O update condicional nao acha o 30: nao muda nenhuma linha e a leitura devolve o 250.
		when(jdbc.update(anyString(), any(), any(), any(), any())).thenReturn(0);

		ReleasePolicy lida = new ReleaseJdbcAdapter(jdbc, 1000).policy(AGORA);

		assertThat(lida.dailyLimit()).isEqualTo(250);
	}

	@Test
	void bancoVazioNasceComOTetoDoAmbiente() {
		JdbcTemplate jdbc = mock(JdbcTemplate.class);
		when(jdbc.query(anyString(), any(RowMapper.class), eq("default"))).thenReturn(List.of());
		when(jdbc.update(anyString(), any(), any(), any(), any())).thenReturn(0);

		assertThat(new ReleaseJdbcAdapter(jdbc, 1000).policy(AGORA).dailyLimit()).isEqualTo(1000);
		assertThat(new ReleaseJdbcAdapter(jdbc, 100).policy(AGORA).dailyLimit()).isEqualTo(100);
	}

	@Test
	void ambienteNoProprioTrintaNaoTrocaNada() {
		JdbcTemplate jdbc = mock(JdbcTemplate.class);
		when(jdbc.query(anyString(), any(RowMapper.class), eq("default"))).thenReturn(List.of(policy(30)));

		assertThat(new ReleaseJdbcAdapter(jdbc, 30).policy(AGORA).dailyLimit()).isEqualTo(30);
		verify(jdbc, never()).update(anyString(), any(), any(), any(), any());
	}

	private static ReleasePolicy policy(int dailyLimit) {
		return new ReleasePolicy(5, 1440, 0, 20, 3, false, AGORA, dailyLimit);
	}

	/** A linha `default` em memoria, como o banco responderia ao select depois do update. */
	private static final class Linha {
		private final AtomicInteger dailyLimit;

		Linha(int dailyLimit) {
			this.dailyLimit = new AtomicInteger(dailyLimit);
		}

		void trocarTeto(Object novo) {
			dailyLimit.set((Integer) novo);
		}

		ReleasePolicy atual() {
			return policy(dailyLimit.get());
		}
	}
}
