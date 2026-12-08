package com.socialcoisa.rede.shared.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * O rótulo `uri` de uma métrica HTTP: estável por rota, sem id, sem nome de pessoa.
 *
 * <p>É o que mantém o número de séries do Prometheus limitado pelo tamanho da lista, e não pelo
 * tráfego. Cada caso abaixo já foi um jeito de a série divergir.</p>
 */
@Tag("critico")
class RotaNormalizadaTests {

	@ParameterizedTest(name = "{0} -> {1}")
	@MethodSource("rotas")
	void o_caminho_bruto_vira_rota_estavel(String caminho, String esperado) {
		assertThat(RotaNormalizada.de(caminho)).isEqualTo(esperado);
	}

	static Stream<Arguments> rotas() {
		return Stream.of(
			// Feed: o id do post nunca aparece.
			Arguments.of("/feed", "/feed"),
			Arguments.of("/feed/posts/post_01J9ZK3M7Q4X", "/feed/posts/{id}"),
			Arguments.of("/feed/posts/post_01J9ZK3M7Q4X/comments", "/feed/posts/{id}/comments"),
			Arguments.of("/feed/posts/post_01J9ZK3M7Q4X/reactions", "/feed/posts/{id}/reactions"),
			Arguments.of("/feed/corporate", "/feed/corporate"),
			Arguments.of("/feed/saved", "/feed/saved"),
			Arguments.of("/api/feed/posts/post_01J9ZK3M7Q4X", "/feed/posts/{id}"),
			// Perfil: o nome de pessoa nunca vira série.
			Arguments.of("/users/ana", "/users/{usuario}"),
			Arguments.of("/users/Ana-Luiza/posts", "/users/{usuario}/posts"),
			Arguments.of("/users/?q=ana", "/users"),
			Arguments.of("/users/by-id/8f14e45f-ceea-467f-a1ce-3f2b6a7d9c11", "/users/by-id/{id}"),
			Arguments.of("/@ana", "/{usuario}"),
			Arguments.of("/ranking?limit=10", "/ranking"),
			// Mensagens e vitrines.
			Arguments.of("/messages/conv_01J9ZK3M7Q4X", "/messages/{id}"),
			Arguments.of("/messages", "/messages"),
			Arguments.of("/jobs/vaga-x", "/jobs/vaga-x"),
			Arguments.of("/communities", "/communities"),
			Arguments.of("/communities/identidade-dev", "/communities/identidade-dev"),
			Arguments.of("/events/event_01J9ZK3M7Q4X", "/events/{id}"),
			// Operacionais.
			Arguments.of("/health", "/health"),
			Arguments.of("/api/health", "/health"),
			Arguments.of("/version", "/version"),
			Arguments.of("/stats/community", "/stats/community"),
			Arguments.of("/admin/monitoring/latency", "/admin/monitoring/latency"),
			Arguments.of("/admin/users/8f14e45f-ceea-467f-a1ce-3f2b6a7d9c11/ban", "/admin/users/{id}"),
			// Template do handler passa intacto (é o rótulo nativo do Micrometer).
			Arguments.of("/feed/posts/{postId}", "/feed/posts/{postId}"),
			Arguments.of("/users/{username}", "/users/{username}"),
			// Sondagem de path aleatório: uma série, não uma por endereço.
			Arguments.of("/wp-admin", "/outra"),
			Arguments.of("/.env", "/outra"),
			Arguments.of("/random/whatever", "/outra"),
			Arguments.of("/", "/"));
	}

	@Test
	void o_mesmo_padrao_para_dois_ids_diferentes() {
		assertThat(RotaNormalizada.de("/feed/posts/post_AAAAAAAAAAA"))
			.isEqualTo(RotaNormalizada.de("/feed/posts/post_BBBBBBBBBBB"));
	}

	@Test
	void nulo_e_vazio_nao_viram_rota_inventada() {
		assertThat(RotaNormalizada.de(null)).isEqualTo("/");
		assertThat(RotaNormalizada.de("   ")).isEqualTo("/");
		assertThat(RotaNormalizada.de("/")).isEqualTo("/");
	}

	@Test
	void o_rotulo_tem_teto_de_tamanho() {
		String enorme = "/feed/" + "x".repeat(500);
		assertThat(RotaNormalizada.de(enorme)).hasSizeLessThanOrEqualTo(160);
	}

	@Test
	void o_meter_filter_troca_so_o_rotulo_uri_da_metrica_http() {
		var id = new io.micrometer.core.instrument.Meter.Id("http.server.requests",
			io.micrometer.core.instrument.Tags.of("method", "GET", "uri", "/feed/posts/post_01J9ZK3M7Q4X",
				"status", "200"),
			null, null, io.micrometer.core.instrument.Meter.Type.TIMER);
		var normalizado = new UriNormalizadaMeterFilter().map(id);
		assertThat(normalizado.getTag("uri")).isEqualTo("/feed/posts/{id}");
		assertThat(normalizado.getTag("method")).isEqualTo("GET");
		assertThat(normalizado.getTag("status")).isEqualTo("200");

		var outro = new io.micrometer.core.instrument.Meter.Id("rede.outbox.pending",
			io.micrometer.core.instrument.Tags.of("uri", "/feed/posts/post_01J9ZK3M7Q4X"), null, null,
			io.micrometer.core.instrument.Meter.Type.GAUGE);
		assertThat(new UriNormalizadaMeterFilter().map(outro).getTag("uri"))
			.isEqualTo("/feed/posts/post_01J9ZK3M7Q4X");
	}
}