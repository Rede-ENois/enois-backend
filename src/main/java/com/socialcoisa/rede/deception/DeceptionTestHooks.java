package com.socialcoisa.rede.deception;

import java.util.HashMap;
import java.util.Map;

/**
 * Ganchos de teste da camada de deception, fora do código de produção: o filtro e o cofre leem os
 * valores aqui (nulos = configuração). Hoje só o liga/desliga do experimento de canários é
 * ajustável em tempo de teste — a {@link DeceptionSettings} é imutável de propósito.
 */
final class DeceptionTestHooks {

	/** Quando não nulo, decide se o experimento de canários está ligado (só para teste). */
	static volatile Boolean experimentos;

	/** Valores dos liga/desliga que o import do catálogo não deixa o binder ver. */
	static final Map<String, Boolean> desligado = new HashMap<>();

	private DeceptionTestHooks() {
	}

	static boolean experimentos(DeceptionSettings settings) {
		Boolean forcado = experimentos;
		return forcado != null ? forcado : Boolean.TRUE.equals(desligado.getOrDefault("experimentos", Boolean.TRUE));
	}
}
