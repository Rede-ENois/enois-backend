package com.socialcoisa.rede.coin.application;

import java.time.Duration;
import java.time.Instant;

import com.socialcoisa.rede.coin.domain.CoinRate;

/**
 * A matemática da cotação automática — pura, sem Spring, testável isoladamente.
 *
 * <p>A cotação é um CONTROLADOR com três sinais:</p>
 * <ul>
 *   <li><b>Giro</b>: uso real da moeda (escrow de marketplace/serviços, P2P com peso menor) e
 *   <b>retorno ao cofre</b> (compras da loja e taxas) contra uma meta de giro.</li>
 *   <li><b>Escassez</b>: quanto menos faíscas restam no cofre em relação ao total, mais cada
 *   faísca vale (multiplicador de 1× a 1×+peso).</li>
 *   <li><b>Emissão</b>: diluição — mais faíscas emitidas para o mesmo uso, menos valor por
 *   faísca.</li>
 * </ul>
 *
 * <p>O passo virou multiplicador da porcentagem de uso: mais volátil que o antigo 1% por rodada,
 * com teto assimétrico — sobe até {@code maxUpStep} (padrão 8%) e cai até {@code maxDownStep}
 * (padrão 5%) por avaliação de 6 h. O preço nunca cai abaixo do piso: um <b>piso evolutivo</b>
 * (fração do pico histórico, nunca abaixo do mínimo) e, quando a faísca encosta em R$ 1,00, um
 * <b>piso reforçado de R$ 0,10 por 30 dias</b> para amortecer a queda. Tudo é limitado por
 * piso/teto de preço.</p>
 */
public final class CoinEconomyCalculator {

	private CoinEconomyCalculator() {
	}

	public record Params(int windowDays, double targetTurnover, double p2pWeight, double maxUsageRatio,
			double scarcityWeight, double sensitivity, double maxUpStep, double maxDownStep, long minMicros,
			long maxMicros, double floorFraction, long boostTriggerMicros, long boostFloorMicros, int boostDays) {

		public static Params defaults() {
			return new Params(30, 0.05, 0.5, 1.0, 0.5, 0.5, 0.08, 0.05,
				CoinRate.MICROS_PER_CENT, CoinRate.MICROS_PER_CENT * 100,
				0.05, 1_000_000L, 100_000L, 30);
		}

		public Params {
			// Parâmetros vêm de env; normaliza para o cálculo nunca ficar sem limites.
			windowDays = Math.max(1, Math.min(windowDays, 365));
			targetTurnover = clamp(targetTurnover, 0.0001, 10);
			p2pWeight = clamp(p2pWeight, 0, 1);
			maxUsageRatio = clamp(maxUsageRatio, 0.01, 100);
			scarcityWeight = clamp(scarcityWeight, 0, 2);
			sensitivity = clamp(sensitivity, 0.01, 5);
			maxUpStep = clamp(maxUpStep, 0.001, 0.5);
			maxDownStep = clamp(maxDownStep, 0.001, 0.5);
			minMicros = Math.max(1, minMicros);
			maxMicros = Math.max(minMicros, maxMicros);
			floorFraction = clamp(floorFraction, 0, 1);
			boostTriggerMicros = Math.max(minMicros, Math.min(boostTriggerMicros, maxMicros));
			boostFloorMicros = Math.max(minMicros, Math.min(boostFloorMicros, maxMicros));
			boostDays = Math.max(1, boostDays);
		}
	}

	/**
	 * O que o ledger mediu na janela (milésimos de faísca).
	 *
	 * @param treasuryInflow compras da loja + taxas de marketplace que VOLTARAM ao cofre
	 * @param treasuryBalance o que ainda está no cofre hoje (escassez)
	 * @param sparkPurchases faíscas vendidas pelo cofre via Pix (procura nova por utilidade)
	 * @param storeSpending faíscas gastas na loja da plataforma (devolvidas ao cofre; utilidade)
	 */
	public record Metrics(long escrowUsage, long p2pUsage, long treasuryInflow, long issuance,
			long circulation, long treasuryBalance, long sparkPurchases, long storeSpending) {

		/** Compatibilidade com as métricas antigas (sem os fluxos de compra/gasto). */
		public Metrics(long escrowUsage, long p2pUsage, long treasuryInflow, long issuance, long circulation,
				long treasuryBalance) {
			this(escrowUsage, p2pUsage, treasuryInflow, issuance, circulation, treasuryBalance, 0, 0);
		}
	}

	public record Result(long usage, long effectiveUsage, double scarcity, double index,
			long suggestedMicros) {
	}

	/** Piso normal evolutivo, pico histórico e fim do piso reforçado (R$ 0,10 por 30 dias). */
	public record FloorState(long floorMicros, long peakMicros, Instant boostUntil) {
	}

	/** Resultado da evolução do piso: novo estado, piso efetivo agora e se o reforço está ativo. */
	public record FloorUpdate(FloorState state, long effectiveFloorMicros, boolean boostActive,
			boolean boostTriggered) {
	}

	/**
	 * Evolui o piso: o pico histórico só sobe; o piso normal é no mínimo {@code floorFraction}
	 * do pico (nunca desce, nunca abaixo do mínimo). Encostar em {@code boostTriggerMicros}
	 * (R$ 1,00) liga/renova o piso reforçado ({@code boostFloorMicros}, R$ 0,10) por
	 * {@code boostDays} dias; expirado o prazo, vale de novo o piso normal evolutivo.
	 */
	public static FloorUpdate updateFloor(FloorState previous, long priceMicros, Instant now, Params params) {
		long peak = Math.max(Math.max(previous.peakMicros(), priceMicros), params.minMicros());
		long evolved = Math.round(peak * params.floorFraction());
		long normalFloor = Math.max(previous.floorMicros(), evolved);
		normalFloor = Math.max(params.minMicros(), Math.min(normalFloor, params.maxMicros()));

		Instant boostUntil = previous.boostUntil();
		if (boostUntil != null && !now.isBefore(boostUntil)) {
			boostUntil = null;
		}
		boolean triggered = priceMicros >= params.boostTriggerMicros();
		if (triggered) {
			boostUntil = now.plus(Duration.ofDays(params.boostDays()));
		}
		boolean active = boostUntil != null && now.isBefore(boostUntil);
		long effective = active ? Math.max(normalFloor, params.boostFloorMicros()) : normalFloor;
		effective = Math.max(params.minMicros(), Math.min(effective, params.maxMicros()));
		return new FloorUpdate(new FloorState(normalFloor, peak, boostUntil), effective, active, triggered);
	}

	/** Piso efetivo para o estado salvo no instante dado (sem alterar nada). */
	public static long effectiveFloor(FloorState floor, Instant now, Params params) {
		long base = Math.max(params.minMicros(), Math.min(floor.floorMicros(), params.maxMicros()));
		boolean active = floor.boostUntil() != null && now.isBefore(floor.boostUntil());
		long effective = active ? Math.max(base, params.boostFloorMicros()) : base;
		return Math.max(params.minMicros(), Math.min(effective, params.maxMicros()));
	}

	/**
	 * O CÁLCULO COMPLETO mensal: o preço sai direto das métricas da janela multiplicando a
	 * âncora pelo índice — NÃO parte do último valor publicado e NÃO passa pelo limite de passo
	 * (a rodada mensal é a validação de referência; piso/teto continuam valendo).
	 */
	public static Result absoluteEvaluate(long anchorMicros, Metrics metrics, Params params) {
		return absoluteEvaluate(anchorMicros, metrics, params, params.minMicros());
	}

	/** Cálculo completo mensal respeitando um piso efetivo (evolutivo ou reforçado). */
	public static Result absoluteEvaluate(long anchorMicros, Metrics metrics, Params params,
			long floorMicros) {
		Core core = core(metrics, params);
		long anchor = Math.max(1, anchorMicros);
		long next = core.circulation() == 0 ? anchor : Math.round(anchor * core.index());
		return new Result(core.usage(), core.effective(),
			Math.round(core.scarcity() * 100) / 100.0, core.index(), clamp(next, params, floorMicros));
	}

	/** Um passo da cotação com o piso base (mínimo configurado). */
	public static Result evaluate(long previousMicros, Metrics metrics, Params params) {
		return evaluate(previousMicros, metrics, params, params.minMicros());
	}

	/**
	 * Um passo da cotação (o período padrão é 6 h). O passo é multiplicativo e assimétrico:
	 * sobe até {@code maxUpStep} e cai até {@code maxDownStep}, sempre respeitando o piso efetivo
	 * (evolutivo ou reforçado) e o teto.
	 */
	public static Result evaluate(long previousMicros, Metrics metrics, Params params,
			long floorMicros) {
		long previous = Math.max(1, previousMicros);
		Core core = core(metrics, params);
		// Sem estoque em circulação não há o que reavaliar: o preço fica onde está (respeitando o piso).
		if (core.circulation() == 0) {
			return new Result(core.usage(), 0, 1.0, 1.0, clamp(previous, params, floorMicros));
		}
		double delta = clamp((core.index() - 1.0) * params.sensitivity(),
			-params.maxDownStep(), params.maxUpStep());
		long next = Math.round(previous * (1.0 + delta));
		return new Result(core.usage(), core.effective(),
			Math.round(core.scarcity() * 100) / 100.0, core.index(), clamp(next, params, floorMicros));
	}

	/** O miolo da conta, compartilhado pelo passo e pelo cálculo completo. */
	record Core(long usage, long circulation, long effective, double scarcity, double index) {
	}

	/** O miolo exposto para os testes da regra (ex.: taxa não conta duas vezes). */
	static Core coreOf(Metrics metrics, Params params) {
		return core(metrics, params);
	}

	static Core core(Metrics metrics, Params params) {
		long circulation = Math.max(0, metrics.circulation());
		long treasury = Math.max(0, metrics.treasuryBalance());
		long escrow = Math.max(0, metrics.escrowUsage());
		long p2p = Math.max(0, metrics.p2pUsage());
		long issuance = Math.max(0, metrics.issuance());
		long purchases = Math.max(0, metrics.sparkPurchases());
		long storeSpending = Math.max(0, metrics.storeSpending());
		// Giro = uso real (escrow, P2P com peso menor) + utilidade econômica: faíscas compradas
		// com dinheiro (nova procura) e faíscas gastas na loja (consumo que volta ao cofre).
		// A taxa P2P (FEE_IN) fica de fora daqui para não ser contada duas vezes.
		long utility = saturatingAdd(purchases, storeSpending);
		long usage = saturatingAdd(saturatingAdd(escrow, p2p), utility);
		if (circulation == 0) {
			return new Core(usage, 0, 0, 1.0, 1.0);
		}

		// Menos faíscas no cofre (em relação ao total) = mais escassez = mais valor por faísca.
		long total = saturatingAdd(treasury, circulation);
		double treasuryRatio = total <= 0 ? 0 : (double) treasury / total;
		double scarcity = 1.0 + params.scarcityWeight() * (1.0 - treasuryRatio);

		// P2P é circulação, não consumo — entra com peso menor. O giro total é limitado a uma volta
		// do estoque por janela: ping-pong entre contas não pode inflar a cotação sozinho.
		double weighted = escrow + p2p * params.p2pWeight() + utility;
		double effective = Math.min(weighted, circulation * params.maxUsageRatio());
		double target = circulation * params.targetTurnover();
		double ratio = target <= 0 ? scarcity : (effective / target) * scarcity;
		double dilution = 1.0 + (double) issuance / circulation;
		return new Core(usage, circulation, Math.round(effective), scarcity, ratio / dilution);
	}

	private static long clamp(long value, Params params, long floorMicros) {
		long lower = Math.max(params.minMicros(), Math.max(1, floorMicros));
		lower = Math.min(lower, params.maxMicros());
		return Math.max(lower, Math.min(value, params.maxMicros()));
	}

	private static double clamp(double value, double min, double max) {
		return Math.max(min, Math.min(value, max));
	}

	private static long saturatingAdd(long a, long b) {
		long sum = a + b;
		return sum < 0 ? Long.MAX_VALUE : sum;
	}
}
