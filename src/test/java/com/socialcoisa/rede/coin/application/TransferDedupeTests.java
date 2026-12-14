package com.socialcoisa.rede.coin.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.coin.domain.CoinEntry;

/** A reserva do Pix repetido: quem falhou antes do ledger pode tentar de novo na hora. */
class TransferDedupeTests {

	private static final String DE = "conta-de";
	private static final String PARA = "conta-para";

	private Instant agora = Instant.parse("2026-12-12T12:00:00Z");

	private final Clock clock = new Clock() {
		@Override
		public ZoneOffset getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(java.time.ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return agora;
		}
	};

	private final TransferDedupe dedupe = new TransferDedupe(clock, 10);

	private static CoinEntry entrada() {
		return new CoinEntry("id-1", DE, -100, CoinEntry.Kind.TRANSFER_OUT, "p2p_x", "", "k", "h0", "h1", agora(), null);
	}

	private static Instant agora() {
		return Instant.parse("2026-12-11T12:00:00Z");
	}

	@Test
	void falhaAntesDoLedgerLiberaOProximoEnvioIdentico() {
		assertThat(dedupe.claim(DE, PARA, 100, "oi")).isTrue();
		// Enquanto a reserva está de pé, o retry é recusado.
		assertThat(dedupe.claim(DE, PARA, 100, "oi")).isFalse();

		dedupe.release(DE, PARA, 100, "oi");

		assertThat(dedupe.claim(DE, PARA, 100, "oi")).isTrue();
	}

	@Test
	void liberarNaoApagaATransferenciaJaGravada() {
		assertThat(dedupe.claim(DE, PARA, 100, "oi")).isTrue();
		dedupe.remember(DE, PARA, 100, "oi", entrada());

		// Um release atrasado (do pedido que já terminou) não pode reabrir a janela do dedupe.
		dedupe.release(DE, PARA, 100, "oi");

		assertThat(dedupe.recent(DE, PARA, 100, "oi")).isNotNull();
		assertThat(dedupe.claim(DE, PARA, 100, "oi")).isFalse();
	}
}
