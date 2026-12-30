package com.socialcoisa.rede.coin.application;

import java.util.List;

import com.socialcoisa.rede.coin.domain.CoinRate;

/**
 * Cotação de compra de faíscas com Pix — pura, sem Spring, testável isoladamente.
 *
 * <p>A pessoa paga um valor fixo em reais (5, 10, 25, 50 ou 100), a plataforma retém uma taxa
 * percentual e converte o líquido pela cotação vigente. Quanto maior a fatia do cofre que a
 * compra representa, maior o impacto no preço efetivo: comprar muitas faíscas de uma vez custa
 * mais caro por faísca. A plataforma não recompra faíscas; o caminho inverso é o gasto dentro
 * do site, que devolve as faíscas ao cofre via {@code PURCHASE}.</p>
 */
public final class CoinPurchasePricing {

	/** Valores fixos de compra em centavos: R$ 5, 10, 25, 50 e 100. */
	public static final List<Long> PRESET_CENTS = List.of(500L, 1_000L, 2_500L, 5_000L, 10_000L);

	private CoinPurchasePricing() {
	}

	public record Params(int feeBps, int impactFullBps, int maxShareBps, long minRateMicros,
			long maxRateMicros) {

		public Params {
			feeBps = Math.max(0, Math.min(5_000, feeBps));
			impactFullBps = Math.max(0, Math.min(100_000, impactFullBps));
			maxShareBps = Math.max(1, Math.min(10_000, maxShareBps));
			minRateMicros = Math.max(1, minRateMicros);
			maxRateMicros = Math.max(minRateMicros, maxRateMicros);
		}
	}

	public record Quote(long amountCents, long feeCents, long netCents, long baseRateMicros,
			long effectiveRateMicros, int impactBps, int shareBps, long sparkAmountMf, boolean allowed) {
	}

	public static Quote quote(long amountCents, long baseRateMicros, long treasuryBalanceMf, Params params) {
		if (amountCents <= 0) {
			throw new IllegalArgumentException("amountCents precisa ser positivo");
		}
		long feeCents = params.feeBps() == 0 ? 0 : ceilDiv(amountCents * params.feeBps(), 10_000L);
		feeCents = Math.min(Math.max(0, amountCents - 1), feeCents);
		long netCents = amountCents - feeCents;
		long baseRate = Math.max(params.minRateMicros(), Math.min(params.maxRateMicros(), baseRateMicros));
		long netMicros = netCents * CoinRate.MICROS_PER_CENT;
		long notionalMf = netMicros * CoinService.SCALE / baseRate;

		long treasury = Math.max(1L, treasuryBalanceMf);
		long maxShareMf = treasury * params.maxShareBps() / 10_000L;
		boolean allowed = notionalMf <= maxShareMf;
		int shareBps = (int) Math.min(10_000L, ceilDiv(notionalMf * 10_000L, treasury));
		// Impacto linear na fatia do cofre: 100% do cofre custaria (1 + impactFullBps/10000)x.
		long impactRaw = params.impactFullBps() * notionalMf / treasury;
		int impactBps = (int) Math.max(0L, Math.min(10_000L, impactRaw));
		long effectiveRate = ceilDiv(baseRate * (10_000L + impactBps), 10_000L);
		effectiveRate = Math.max(baseRate, Math.min(params.maxRateMicros(), effectiveRate));
		long sparkAmountMf = netMicros * CoinService.SCALE / effectiveRate;
		return new Quote(amountCents, feeCents, netCents, baseRate, effectiveRate, impactBps, shareBps,
			sparkAmountMf, allowed);
	}

	private static long ceilDiv(long numerator, long denominator) {
		return numerator / denominator + (numerator % denominator == 0 ? 0 : 1);
	}
}
