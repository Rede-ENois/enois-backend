package com.socialcoisa.rede.media.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

/**
 * A barreira publico/privado da politica: o que pode ir para o fallback publico e o que NUNCA
 * pode, mesmo que a B7 esteja fora do ar.
 */
class MediaFallbackPolicyImplTests {

	private static final String KEY = "uploads/media_1/file.png";

	private MediaFallbackPolicyImpl policy(boolean enabled, long maxBytes, long imageMs, long videoMs, String token,
			String repo) {
		return new MediaFallbackPolicyImpl(enabled, maxBytes, imageMs, videoMs, token, repo);
	}

	private MediaFallbackPolicyImpl ligada() {
		return policy(true, 5 * 1024 * 1024, 1000, 5000, "token", "Rede-ENois/public-assets");
	}

	@Test
	void imagemDePropositoPublicoPassa() {
		assertThat(ligada().classify("POST_IMAGE", KEY, "image/png", 100).eligible()).isTrue();
		assertThat(ligada().classify("avatar", KEY, "image/webp", 100).eligible()).isTrue();
		assertThat(ligada().classify("FIGURINHA", KEY, "image/gif", 100).eligible()).isTrue();
	}

	@Test
	void semPropositoOuPropositoPrivadoDeForaNegados() {
		assertThat(ligada().classify(null, KEY, "image/png", 100).eligible()).isFalse();
		assertThat(ligada().classify("", KEY, "image/png", 100).eligible()).isFalse();
		assertThat(ligada().classify("REPORT_CAPTURE", KEY, "image/png", 100).eligible()).isFalse();
		assertThat(ligada().classify("PRIVATE_MESSAGE", KEY, "image/png", 100).eligible()).isFalse();
		assertThat(ligada().classify("RESUME", KEY, "image/png", 100).eligible()).isFalse();
		assertThat(ligada().classify("QUALQUER_COISA", KEY, "image/png", 100).eligible()).isFalse();
	}

	@Test
	void prefixoPrivadoNegadoMesmoComPropositoPublico() {
		assertThat(ligada().classify("POST_IMAGE", "reports/capture/media_1/file.png", "image/png", 100).eligible())
			.isFalse();
		assertThat(ligada().classify("POST_IMAGE", "paginas/media_1/p1.png", "image/png", 100).eligible()).isFalse();
	}

	@Test
	void naoImagemVaziaOuAcimaDoTetoNegados() {
		assertThat(ligada().classify("POST_VIDEO", KEY, "video/mp4", 100).eligible()).isFalse();
		assertThat(ligada().classify("POST_IMAGE", KEY, "application/pdf", 100).eligible()).isFalse();
		assertThat(ligada().classify("POST_IMAGE", KEY, "image/png", 0).eligible()).isFalse();
		assertThat(ligada().classify("POST_IMAGE", KEY, "image/png", 6 * 1024 * 1024).eligible()).isFalse();
	}

	@Test
	void tetoDeLatenciaUmaSegundoParaImagemECincoParaVideo() {
		assertThat(ligada().primaryLatencyLimit("image/png")).isEqualTo(Duration.ofSeconds(1));
		assertThat(ligada().primaryLatencyLimit("video/mp4")).isEqualTo(Duration.ofSeconds(5));
		assertThat(ligada().primaryLatencyLimit("audio/mpeg")).isEqualTo(Duration.ofSeconds(5));
	}

	@Test
	void disponivelSoComLigadaETokenERepo() {
		assertThat(ligada().available()).isTrue();
		assertThat(policy(false, 1000, 1000, 5000, "token", "Rede-ENois/public-assets").available()).isFalse();
		assertThat(policy(true, 1000, 1000, 5000, "", "Rede-ENois/public-assets").available()).isFalse();
		assertThat(policy(true, 1000, 1000, 5000, "token", "").available()).isFalse();
	}
}
