package com.socialcoisa.rede.importlinkedin;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

/** Os padrões do texto colado: o que casa continua casando e uma linha hostil não trava. */
class LinkedinProfileTextPatternsTests {

	@Test
	void reconheceAsTresFormasDeFaixa() {
		assertThat(LinkedinProfileBuilder.faixaPeloPadrao("mar de 2021 - o momento · 4 anos")).isNotNull();
		assertThat(LinkedinProfileBuilder.faixaPeloPadrao("Jan 2020 - Jun 2022")).isNotNull();
		// Só o FAIXA_ANOS casa "2015 - 2019": o FAIXA_MESES exige o mês de três letras antes do ano.
		assertThat(LinkedinProfileBuilder.faixaPeloPadrao("2015 - 2019")).containsExactly("2015", "2019");
	}

	@Test
	void naoEhFaixaQuandoFaltaOAno() {
		assertThat(LinkedinProfileBuilder.faixaPeloPadrao("Desenvolvedora Backend")).isNull();
		assertThat(LinkedinProfileBuilder.faixaPeloPadrao("desde 2015")).isNull();
		// "2015 - " casa o FAIXA_ANOS com o lado direito vazio: o `{1,}` não aceita linha vazia.
		assertThat(LinkedinProfileBuilder.faixaPeloPadrao("2015 - ")).isNull();
	}

	@Test
	void reconheceOEmitido() {
		assertThat(LinkedinProfileBuilder.emitido("Emitido em mar de 2022 · Sem validade")).isTrue();
		assertThat(LinkedinProfileBuilder.emitido("Issued Jan 2020")).isTrue();
		assertThat(LinkedinProfileBuilder.emitido("Oracle")).isFalse();
	}

	@Test
	void linhaHostilNaoTravaOSPadroes() {
		// O achado do CodeQL: quantificador aberto sobre uma linha longa. Nos padrões novos a linha
		// que NÃO casa (sem o separador, com milhares de espaços) é o caminho que antes fazia o
		// backtracking; o teste põe um teto para um regresso não passar em silêncio.
		String semSeparador = "mar de 2021" + " ".repeat(50_000);
		String semMarca = " ".repeat(50_000) + "a".repeat(50_000);
		long inicio = System.nanoTime();
		assertThat(LinkedinProfileBuilder.faixaPeloPadrao(semSeparador)).isNull();
		assertThat(LinkedinProfileBuilder.emitido(semMarca)).isFalse();
		assertThat(Duration.ofNanos(System.nanoTime() - inicio)).isLessThan(Duration.ofSeconds(1));
	}
}
