package com.socialcoisa.rede.shared.observability;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import io.prometheus.metrics.model.snapshots.ClassicHistogramBuckets;
import io.prometheus.metrics.model.snapshots.HistogramSnapshot;

/**
 * Latência p50/p95/p99 por rota, lida do próprio Micrometer do pod.
 *
 * <p>A série é a mesma que o Prometheus coleta (`http.server.requests`, histograma ligado em
 * `application.properties`), com o rótulo `uri` já normalizado. A diferença é o recorte: só as
 * rotas deste pod, agregadas desde o boot — serve para conferir na hora o efeito de uma mudança
 * ("esta rota piorou?") sem esperar raspagem nem painel.</p>
 *
 * <p><b>O que este número não é:</b> a janela é do processo, não de N minutos; o dado é por pod
 * (dois pods, duas linhas) e um reinício zera. Tendência, janela móvel e comparação entre pods
 * continuam sendo o Prometheus — as consultas estão em {@code docs/PERFORMANCE.md}.</p>
 *
 * <p>Os percentis saem dos buckets do próprio registry Prometheus, os mesmos que alimentam o
 * {@code histogram_quantile} do painel. Registry que não seja o Prometheus (os testes com
 * {@code SimpleMeterRegistry}) devolve contagem e máximo, e percentil -1 — a ausência é dita,
 * nunca inventada.</p>
 */
public class LatenciaPorRota {

	/** Quantas rotas o relatório devolve, no máximo: mais que isso não cabe numa leitura. */
	static final int MAX_ROTAS = 40;

	private final MeterRegistry registry;

	public LatenciaPorRota(MeterRegistry registry) {
		this.registry = registry;
	}

	/**
	 * Uma linha por série de rota (o Micrometer já separa por método e status), da mais lenta
	 * (p99) para a mais rápida.
	 *
	 * @param rota filtro opcional: só as rotas que contêm o texto (sem diferença de caixa)
	 * @param limite quantas linhas devolver; 0 ou negativo vale o teto do relatório
	 */
	public List<RotaDaJanela> rotas(String rota, int limite) {
		String filtro = rota == null ? "" : rota.trim().toLowerCase(Locale.ROOT);
		Map<String, Regua> series = seriesDoPrometheus();
		List<RotaDaJanela> linhas = new ArrayList<>();
		for (Meter meter : registry.getMeters()) {
			if (!(meter instanceof Timer timer) || !RotaNormalizada.METRICA_HTTP.equals(meter.getId().getName())) {
				continue;
			}
			String uri = meter.getId().getTag(RotaNormalizada.TAG_URI);
			if (uri == null || (!filtro.isEmpty() && !uri.toLowerCase(Locale.ROOT).contains(filtro))) {
				continue;
			}
			var snapshot = timer.takeSnapshot();
			long contagem = snapshot.count();
			Regua regua = series.get(uri);
			linhas.add(new RotaDaJanela(uri, meter.getId().getTag("method"), meter.getId().getTag("status"), contagem,
				percentil(contagem, regua, 0.5), percentil(contagem, regua, 0.95), percentil(contagem, regua, 0.99),
				snapshot.max(TimeUnit.MILLISECONDS)));
		}
		// Ordena por p99, mas série sem amostra calculada não encabeça a fila por causa do -1.
		linhas.sort(Comparator.comparingDouble(LatenciaPorRota::p99Comparavel).reversed()
			.thenComparing(Comparator.comparingLong(RotaDaJanela::contagem).reversed()));
		int teto = limite <= 0 ? MAX_ROTAS : Math.min(limite, MAX_ROTAS);
		return List.copyOf(linhas.size() > teto ? linhas.subList(0, teto) : linhas);
	}

	/**
	 * A chave da ordenação. Sem percentil a linha vale MENOS que qualquer medida — e o `max` dela
	 * não entra: uma rota de 9 s sem histograma encabeçaria a lista por ter o maior máximo, e o
	 * operador olharia primeiro para o que ninguém mediu. Antes de usar o `max` aqui, o número -1
	 * fazia a linha mediana com mega de 8 s encabeçar a fila.
	 */
	static double p99Comparavel(RotaDaJanela linha) {
		return linha.p99Ms() < 0 ? Double.NEGATIVE_INFINITY : linha.p99Ms();
	}

	private static double percentil(long contagem, Regua regua, double alvo) {
		// A exposição do Prometheus guarda segundos.
		double segundos = QuantilDoHistograma.de(contagem, regua, alvo);
		return segundos < 0 ? -1 : segundos * 1000.0;
	}

	/**
	 * Régua por rota, somada entre método e status (o gate é da rota, não de um status), a partir
	 * do histograma que o registry já mantém.
	 */
	private Map<String, Regua> seriesDoPrometheus() {
		if (!(registry instanceof PrometheusMeterRegistry prometheus)) {
			return Map.of();
		}
		String nome = RotaNormalizada.METRICA_HTTP.replace('.', '_') + "_seconds";
		Map<String, List<HistogramSnapshot.HistogramDataPointSnapshot>> porRota = new HashMap<>();
		for (var metametrica : prometheus.getPrometheusRegistry().scrape()) {
			if (!(metametrica instanceof HistogramSnapshot histograma)
					|| !nome.equals(histograma.getMetadata().getPrometheusName())) {
				continue;
			}
			for (var ponto : histograma.getDataPoints()) {
				ClassicHistogramBuckets buckets = ponto.getClassicBuckets();
				String uri = ponto.getLabels().get(RotaNormalizada.TAG_URI);
				// Sem fronteiras não há percentil: somar zero daria uma ausência falsa.
				if (uri != null && buckets != null && buckets.size() > 0) {
					porRota.computeIfAbsent(uri, chave -> new ArrayList<>()).add(ponto);
				}
			}
		}
		Map<String, Regua> somados = new HashMap<>();
		porRota.forEach((uri, pontos) -> somados.put(uri, somar(pontos)));
		return somados;
	}

	/**
	 * Soma as séries de método e status numa só, ordenando as fronteiras do snapshot.
	 *
	 * <p>O iterador do snapshot não garante ordem; o quantil exige acumulado crescente. A soma
	 * usa a contagem absoluta por fronteira (snapshot de {@code HistogramSnapshot} já é acumulada
	 * e monotônica dentro de cada série).</p>
	 */
	static Regua somar(List<HistogramSnapshot.HistogramDataPointSnapshot> pontos) {
		// Fronteira e acumulado da série de referência, casados por POSIÇÃO: o iterador do
		// snapshot não garante ordem, então os dois lados saem do mesmo laço.
		ClassicHistogramBuckets referencia = pontos.get(pontos.size() - 1).getClassicBuckets();
		int total = referencia.size();
		double[] limites = new double[total];
		long[] acumulados = new long[total];
		int i = 0;
		for (var bucket : referencia) {
			limites[i] = bucket.getUpperBound();
			acumulados[i] = bucket.getCount();
			i++;
		}
		// O acumulado nunca cai: se o snapshot vier como contagem por bucket, o prefixo se refaz.
		for (int j = 1; j < total; j++) {
			if (acumulados[j] < acumulados[j - 1]) {
				for (int k = 1; k < total; k++) {
					acumulados[k] += acumulados[k - 1];
				}
				break;
			}
		}
		// As outras séries (status diferentes) somam na fronteira correspondente.
		for (var ponto : pontos) {
			if (ponto == pontos.get(pontos.size() - 1)) {
				continue;
			}
			int k = 0;
			for (var bucket : ponto.getClassicBuckets()) {
				if (k < total && Double.compare(limites[k], bucket.getUpperBound()) == 0) {
					acumulados[k] += bucket.getCount();
				}
				k++;
			}
		}
		// Acumulado que não cresce não volta atrás: série reiniciada não gera contagem negativa.
		for (int j = 1; j < total; j++) {
			acumulados[j] = Math.max(acumulados[j], acumulados[j - 1]);
		}
		return new Regua(limites, acumulados);
	}

	/** Idade do processo: a janela real do relatório. */
	public static java.time.Duration janelaDoProcesso() {
		return java.time.Duration.ofMillis(ManagementFactory.getRuntimeMXBean().getUptime());
	}

	/**
	 * Uma rota no histórico do pod.
	 *
	 * @param rota template normalizado (`/feed/posts/{id}`), nunca o id
	 * @param contagem requisições desde o início do processo
	 * @param p50Ms mediana em milissegundos; -1 quando não há amostra
	 */
	public record RotaDaJanela(String rota, String metodo, String status, long contagem, double p50Ms, double p95Ms,
			double p99Ms, double maxMs) {
	}

	/**
	 * Acumulado por fronteira, em segundos; a última fronteira é +Inf.
	 *
	 * <p>O snapshot do Prometheus entrega acumulado; o construtor público de
	 * {@code ClassicHistogramBuckets} espera contagem por bucket. Este par simples evita a
	 * conversão que perdia a forma do dado — é o que o quantil lê.</p>
	 */
	record Regua(double[] limites, long[] acumulados) {
	}
}