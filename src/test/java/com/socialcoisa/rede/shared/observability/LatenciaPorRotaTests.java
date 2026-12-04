package com.socialcoisa.rede.shared.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;

/**
 * O gate de diagnóstico de latência e o normalizador, no registry real.
 *
 * <p>O que fica provado, com o mesmo {@code PrometheusMeterRegistry} que roda em produção:</p>
 * <ul>
 * <li>o caminho com id vira a série da rota — dois posts diferentes ocupam UMA série;</li>
 * <li>o relatório devolve p50/p95/p99 em milissegundos, da rota mais lenta para a mais rápida;</li>
 * <li>o filtro de caminho restringe as linhas ao tema pedido;</li>
 * <li>o normalizador não toca meter de negócio.</li>
 * </ul>
 */
@Tag("critico")
class LatenciaPorRotaTests {

	private PrometheusMeterRegistry registry() {
		PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
		registry.config().meterFilter(new UriNormalizadaMeterFilter());
		return registry;
	}

	private static void registrar(MeterRegistry registry, String uri, String status, long... ms) {
		var timer = io.micrometer.core.instrument.Timer.builder(RotaNormalizada.METRICA_HTTP)
			.tags(Tags.of("method", "GET", "uri", uri, "status", status))
			.publishPercentileHistogram()
			.distributionStatisticExpiry(Duration.ofMinutes(10))
			.register(registry);
		for (long valor : ms) {
			timer.record(valor, TimeUnit.MILLISECONDS);
		}
	}

	@Test
	void dois_posts_diferentes_ocupam_a_mesma_serie() {
		MeterRegistry registry = registry();
		registrar(registry, "/feed/posts/post_AAAAAAAAAAA", "200", 5);
		registrar(registry, "/feed/posts/post_BBBBBBBBBBB", "200", 7);

		var ids = registry.getMeters()
			.stream()
			.map(Meter::getId)
			.filter(id -> id.getName().equals(RotaNormalizada.METRICA_HTTP))
			.map(id -> id.getTag(RotaNormalizada.TAG_URI))
			.toList();
		assertThat(ids).containsExactly("/feed/posts/{id}");
	}

	@Test
	void o_relatorio_devolve_p50_p95_p99_em_milissegundos_da_mais_lenta() {
		MeterRegistry registry = registry();
		// Os buckets do Micrometer são grosseiros; os valores ficam nos centros deles.
		registrar(registry, "/feed", "200", 1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
		registrar(registry, "/feed/posts/post_AAAAAAAAAAA", "200", 110, 210, 310, 410, 510);

		var linhas = new LatenciaPorRota(registry).rotas(null, 10);

		assertThat(linhas).hasSize(2);
		var posts = linhas.get(0);
		assertThat(posts.rota()).isEqualTo("/feed/posts/{id}");
		assertThat(posts.contagem()).isEqualTo(5);
		// O p50 estimado cai no bucket 0.358 s: a estimativa é do histograma, não do valor exato.
		assertThat(posts.p50Ms()).isBetween(100.0, 450.0);
		assertThat(posts.p95Ms()).isBetween(200.0, 600.0);
		assertThat(posts.p99Ms()).isGreaterThanOrEqualTo(posts.p95Ms()).isGreaterThanOrEqualTo(posts.p50Ms());
		assertThat(posts.maxMs()).isBetween(500.0, 511.0);
		assertThat(linhas.get(1).rota()).isEqualTo("/feed");
		assertThat(linhas.get(1).p50Ms()).isLessThan(posts.p50Ms());
	}

	@Test
	void o_filtro_de_rota_deixa_so_o_tema_pedido() {
		MeterRegistry registry = registry();
		registrar(registry, "/feed", "200", 3);
		registrar(registry, "/users/ana", "200", 4);
		registrar(registry, "/messages/conv_01J9ZK3M7Q4X", "200", 5);

		var latencia = new LatenciaPorRota(registry);
		assertThat(latencia.rotas("feed", 10)).extracting(LatenciaPorRota.RotaDaJanela::rota).containsExactly("/feed");
		assertThat(latencia.rotas("USERS", 10)).extracting(LatenciaPorRota.RotaDaJanela::rota)
			.containsExactly("/users/{usuario}");
		assertThat(latencia.rotas("messages", 10)).extracting(LatenciaPorRota.RotaDaJanela::rota)
			.containsExactly("/messages/{id}");
	}

	@Test
	void meter_de_negocio_passa_intacto() {
		MeterRegistry registry = registry();
		registry.counter("rede.outbox.pending", "uri", "/qualquer/id_123456789").increment();
		assertThat(registry.get("rede.outbox.pending").counter().getId().getTag("uri"))
			.isEqualTo("/qualquer/id_123456789");
	}

	@Test
	void base_de_registry_que_nao_e_prometheus_diz_ausencia_de_percentil() {
		// SimpleMeterRegistry não tem histograma: contagem e máximo valem, percentil é -1.
		var simples = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
		registrar(simples, "/feed", "200", 10, 20);
		var linha = new LatenciaPorRota(simples).rotas(null, 1).get(0);
		assertThat(linha.contagem()).isEqualTo(2);
		assertThat(linha.maxMs()).isBetween(20.0, 21.0);
		assertThat(linha.p95Ms()).isEqualTo(-1);
	}

	@Test
	void rota_sem_amostra_nao_encabeca_o_relatorio() {
		MeterRegistry registry = registry();
		registrar(registry, "/feed", "200", 10);
		// Timer criado e não usado: aparece no registro, mas sem amostra.
		io.micrometer.core.instrument.Timer.builder(RotaNormalizada.METRICA_HTTP)
			.tags(Tags.of("method", "GET", "uri", "/users/{usuario}", "status", "200"))
			.register(registry);

		var linhas = new LatenciaPorRota(registry).rotas(null, 10);
		assertThat(linhas.get(0).rota()).isEqualTo("/feed");
		assertThat(linhas.get(1).contagem()).isZero();
		assertThat(linhas.get(1).p99Ms()).isEqualTo(-1);
	}
}