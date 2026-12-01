package com.socialcoisa.rede.figurinhas.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.profile.application.ReputationService;
import com.socialcoisa.rede.shared.web.ApiException;

/** O piso de reputação do envio: 100, e nada além disso. */
class FigurinhaEnvioPolicyTests {

	private static final String PESSOA = "user-1";

	private final ReputationService reputations = mock(ReputationService.class);
	private final FigurinhaEnvioPolicy policy = new FigurinhaEnvioPolicy(reputations);

	@Test
	void exatamenteCemDeReputacaoJaLiberaOEnvio() {
		quemTem(100);

		FigurinhaEnvioPolicy.Decisao decisao = policy.exigir(PESSOA);

		assertThat(decisao.pode()).isTrue();
		assertThat(decisao.reputacao()).isEqualTo(100);
		assertThat(decisao.reputacaoMinima()).isEqualTo(FigurinhaEnvioPolicy.REPUTACAO_MINIMA);
		assertThat(decisao.motivo()).isNull();
	}

	@Test
	void noventaENoveAindaNaoLibera() {
		quemTem(99);

		assertThat(policy.avaliar(PESSOA).pode()).isFalse();
		assertThatThrownBy(() -> policy.exigir(PESSOA)).isInstanceOfSatisfying(ApiException.class, erro -> {
			assertThat(erro.status()).isEqualTo(403);
			assertThat(erro.code()).isEqualTo("LOW_REPUTATION");
			assertThat(erro.getMessage()).contains("100").contains("99");
		});
	}

	@Test
	void aReputacaoCalculadaEDecididaSozinha() {
		// A verificação civil não entra na conta aqui: reputação calculada é a regra, e a conta só
		// ganha reputação verificada.
		quemTem(600);

		FigurinhaEnvioPolicy.Decisao decisao = policy.avaliar(PESSOA);

		assertThat(decisao.pode()).isTrue();
		assertThat(decisao.reputacao()).isEqualTo(600);
	}

	private void quemTem(int reputacao) {
		when(reputations.reputationOf(PESSOA)).thenReturn(reputacao);
	}
}