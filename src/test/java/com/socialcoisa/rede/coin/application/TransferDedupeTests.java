package com.socialcoisa.rede.coin.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.coin.domain.CoinEntry;

/**
 * A janela de "mesmo Pix repetido": o duplo clique não chega duas vezes ao ledger e um envio que
 * falha no meio LIBERA a chave — senão o retry do navegador fica recusado com 409 até a janela
 * acabar.
 */
class TransferDedupeTests {

	private static final String DE = "conta-de";
	private static final String PARA = "conta-para";
	private static final long VALOR = 400_000;
	private static final Instant AGORA = Instant.parse("2026-12-14T12:00:00Z");

	private Instant agora = AGORA;

	private final Clock clock = new Clock() {
		@Override
		public ZoneOffset getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return agora;
		}
	};

	private final TransferDedupe dedupe = new TransferDedupe(clock, 10);

	private static CoinEntry entrada(String ref) {
		return CoinEntry.create("ce_" + ref, DE, -VALOR, CoinEntry.Kind.TRANSFER_OUT, ref, "jogo", null, null, null,
			AGORA);
	}

	@Test
	void falhaAntesDoLedgerLiberaOProximoEnvioIdentico() {
		assertThat(dedupe.claim(DE, PARA, VALOR, "jogo")).as("primeiro pedido reserva").isTrue();
		// Enquanto a reserva está de pé, o retry é recusado.
		assertThat(dedupe.claim(DE, PARA, VALOR, "jogo")).as("duplo clique simultâneo é recusado").isFalse();

		dedupe.release(DE, PARA, VALOR, "jogo");

		assertThat(dedupe.claim(DE, PARA, VALOR, "jogo")).as("depois da falha, o retry passa").isTrue();
	}

	@Test
	void liberarNaoApagaATransferenciaJaGravada() {
		assertThat(dedupe.claim(DE, PARA, VALOR, "jogo")).isTrue();
		dedupe.remember(DE, PARA, VALOR, "jogo", entrada("p2p_a"));

		// Um release atrasado (do pedido que já terminou) não pode reabrir a janela do dedupe.
		dedupe.release(DE, PARA, VALOR, "jogo");

		assertThat(dedupe.recent(DE, PARA, VALOR, "jogo")).as("o lembrete do Pix gravado continua").isNotNull();
		assertThat(dedupe.claim(DE, PARA, VALOR, "jogo")).isFalse();
	}

	@Test
	void semALiberacaoAChaveFicaPresaAteAJanelaAcabar() {
		// A prova do defeito: o envio falhou depois do claim e ninguém liberou.
		TransferDedupe preso = new TransferDedupe(clock, 10);
		assertThat(preso.claim(DE, PARA, VALOR, "jogo")).isTrue();

		assertThat(preso.claim(DE, PARA, VALOR, "jogo")).as("preso até o fim da janela").isFalse();

		agora = agora.plus(Duration.ofSeconds(11));
		assertThat(preso.claim(DE, PARA, VALOR, "jogo")).as("a reserva vencida é trocada").isTrue();
	}

	@Test
	void liberarUmPedidoJaCommitadoNaoDerrubaOLembrete() {
		// O `release` só tira a reserva em andamento: um envio que chegou ao ledger continua
		// deduplicado mesmo se o caminho de erro for executado depois.
		assertThat(dedupe.claim(DE, PARA, VALOR, "jogo")).as("o envio reservou").isTrue();
		dedupe.remember(DE, PARA, VALOR, "jogo", entrada("p2p_a"));

		dedupe.release(DE, PARA, VALOR, "jogo");

		assertThat(dedupe.recent(DE, PARA, VALOR, "jogo")).as("envio já commitado continua deduplicado")
			.isNotNull();
	}

	@Test
	void reservaVencidaEhLiberada() {
		assertThat(dedupe.claim(DE, PARA, VALOR, "jogo")).isTrue();
		agora = agora.plus(Duration.ofSeconds(11));

		dedupe.release(DE, PARA, VALOR, "jogo");

		assertThat(dedupe.recent(DE, PARA, VALOR, "jogo")).isNull();
	}

	@Test
	void janelaZeroDesligaTudo() {
		TransferDedupe desligado = new TransferDedupe(clock, 0);

		desligado.remember(DE, PARA, VALOR, "jogo", entrada("p2p_a"));

		assertThat(desligado.recent(DE, PARA, VALOR, "jogo")).isNull();
		assertThat(desligado.claim(DE, PARA, VALOR, "jogo")).isTrue();
	}

	@Test
	void lembreteValeEnquantoAJanelaCorreEEspiraDepois() {
		TransferDedupe janela = new TransferDedupe(clock, 10);
		janela.remember(DE, PARA, VALOR, "jogo", entrada("p2p_a"));
		assertThat(janela.recent(DE, PARA, VALOR, "jogo").refId()).isEqualTo("p2p_a");

		agora = agora.plus(Duration.ofSeconds(11));

		assertThat(janela.recent(DE, PARA, VALOR, "jogo")).as("depois da janela, o mesmo Pix sai de novo").isNull();
	}
}
