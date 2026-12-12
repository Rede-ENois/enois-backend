package com.socialcoisa.rede.feed.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Os limites por tipo: cada formato tem a sua medida, e nenhum desceu do valor que existia. */
class PostContentLimitsTests {

	@Test
	void cadaFormatoTemASuaMedida() {
		// Formato curto: a leveza e o ponto.
		assertThat(PostContentLimits.of(PostType.DIVERTIDO)).isEqualTo(400);
		assertThat(PostContentLimits.of(PostType.MOMENT)).isEqualTo(500);
		assertThat(PostContentLimits.of(PostType.INSTANTE)).isEqualTo(500);
		assertThat(PostContentLimits.of(PostType.POLL)).isEqualTo(400);
		// Tom: um argumento ou uma avaliacao.
		assertThat(PostContentLimits.of(PostType.REVIEW)).isEqualTo(2_000);
		assertThat(PostContentLimits.of(PostType.INSIGHT)).isEqualTo(2_000);
		// Vitrine: o anuncio aponta para o detalhe.
		assertThat(PostContentLimits.of(PostType.OPPORTUNITY)).isEqualTo(3_000);
		// Texto com peso: contexto de verdade.
		assertThat(PostContentLimits.of(PostType.COMPLAINT)).isEqualTo(5_000);
		assertThat(PostContentLimits.of(PostType.PROJECT)).isEqualTo(5_000);
		assertThat(PostContentLimits.of(PostType.NEWS)).isEqualTo(5_000);
		assertThat(PostContentLimits.of(PostType.QUESTION)).isEqualTo(5_000);
		assertThat(PostContentLimits.of(PostType.BUSINESS)).isEqualTo(5_000);
		// Artefato: passo a passo, codigo, log.
		assertThat(PostContentLimits.of(PostType.TUTORIAL)).isEqualTo(10_000);
		assertThat(PostContentLimits.of(PostType.ARTICLE)).isEqualTo(10_000);
		assertThat(PostContentLimits.of(PostType.PAGE)).isEqualTo(10_000);
		// Sem tipo (e tipo sem entrada propria): o padrao.
		assertThat(PostContentLimits.of(null)).isEqualTo(1_200);
	}

	@Test
	void nenhumTipoPassaDoTetoDeTexto() {
		for (PostType tipo : PostType.values()) {
			assertThat(PostContentLimits.of(tipo)).isLessThanOrEqualTo(PostContentLimits.TETO);
		}
	}
}
