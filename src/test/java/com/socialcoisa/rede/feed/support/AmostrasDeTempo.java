package com.socialcoisa.rede.feed.support;

import java.util.Arrays;
import java.util.Locale;

/** Relatório de latência dos testes do feed: guarda as amostras e imprime média, p50 e p95. */
public final class AmostrasDeTempo {

	private final long[] nanos;

	public AmostrasDeTempo(long[] amostras) {
		this.nanos = amostras.clone();
		Arrays.sort(this.nanos);
	}

	public int total() {
		return nanos.length;
	}

	public long mediaMicros() {
		long soma = 0;
		for (long amostra : nanos) {
			soma += amostra;
		}
		return soma / nanos.length / 1_000;
	}

	public long p50Micros() {
		return percentil(50) / 1_000;
	}

	public long p95Micros() {
		return percentil(95) / 1_000;
	}

	public long maxMicros() {
		return nanos[nanos.length - 1] / 1_000;
	}

	/** Uma linha só, para o log do teste ficar legível na saída do Maven. */
	public String relatorio(String rotulo) {
		return String.format(Locale.ROOT, "%s: n=%d media=%.3fms p50=%.3fms p95=%.3fms max=%.3fms", rotulo,
			total(), mediaMicros() / 1000.0, p50Micros() / 1000.0, p95Micros() / 1000.0, maxMicros() / 1000.0);
	}

	private long percentil(int p) {
		int indice = (int) Math.ceil(p / 100.0 * nanos.length) - 1;
		return nanos[Math.max(0, Math.min(nanos.length - 1, indice))];
	}
}