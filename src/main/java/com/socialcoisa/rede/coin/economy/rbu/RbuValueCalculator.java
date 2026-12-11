package com.socialcoisa.rede.coin.economy.rbu;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * O valor diário do RBU a partir do LASTRO e do PREÇO da faísca.
 *
 * <p>A regra, em três passos:</p>
 * <ol>
 *   <li><b>Lastro disponível</b>: o que o cofre tem hoje mais o que ainda está na reserva do RBU
 *   (já pago e não distribuído), tirando a reserva operacional. O que já foi distribuído às
 *   pessoas NÃO é lastro (a RBU não sai de saldo de usuário).</li>
 *   <li><b>Teto por pessoa por dia</b>: o lastro divide por {@code runwayDays} dias e pela base
 *   elegível — é o maior valor que dá para manter sem acabar o cofre no horizonte.</li>
 *   <li><b>Preço da faísca</b>: essa quantidade de faíscas é convertida pelos micro-reais da
 *   cotação vigente. <b>Só abaixa</b>: a faísca cara não infla o direito; a faísca barata faz o
 *   direito comprar o mesmo que antes.</li>
 * </ol>
 *
 * <p>Ao final o valor é limitado à variação máxima (de um dia para o outro) e à faixa configurada,
 * arredondado para BAIXO em milésimos inteiros — nunca em cima, para não gastar o que não há.</p>
 *
 * <p>Este cálculo é puro: não lê banco, não grava, não olha o relógio. Quem decide quando rodar é
 * o {@link RbuDistributor}, e quem registra o resultado histórico é o {@link RbuStore}.</p>
 */
public final class RbuValueCalculator {

	/** Cotação de referência do sistema na primeira publicação (R$ 0,01 por faísca). */
	public static final long REFERENCE_MICROS = 10_000L;

	/**
	 * A faísca vale {@code rate/ref} do que valia na referência. A cotação NÃO é alimentada pelo
	 * próprio RBU (ela tem livro e fonte próprios): usá-la aqui não cria laço — mas só ABAIXA o
	 * direito por faísca (a faísca cara não infla o RBU) e nunca fica acima de 1×.
	 */
	static final long MAX_PRICE_MULTIPLIER = REFERENCE_MICROS;

	private RbuValueCalculator() {
	}

	/**
	 * O que o cálculo vê do mundo: o lastro, a base elegível e a cotação.
	 *
	 * @param treasuryMf saldo do cofre da tesouraria agora
	 * @param rbuReserveMf o que está reservado ao RBU e ainda não foi pago
	 * @param eligible quem receberia no dia (a base que divide o lastro)
	 * @param rateMicros cotação vigente (micro-reais por faísca)
	 */
	public record Inputs(long treasuryMf, long rbuReserveMf, long eligible, long rateMicros) {
	}

	/**
	 * O que o cálculo viu (vai para o painel do admin, para explicar o valor do dia).
	 *
	 * @param treasuryMf saldo do cofre hoje
	 * @param rbuReserveMf o que está na reserva do RBU (pago e não distribuído)
	 * @param operationalReserveMf parcela dos dois guardada como reserva operacional
	 * @param runwayDays dias que o lastro deve cobrir
	 * @param eligible base elegível usada na divisão
	 * @param rateMicros cotação vigente (micro-reais por faísca)
	 * @param referenceMicros a cotação de referência
	 * @param trend uma faísca está valendo mais, menos ou o mesmo que a referência
	 */
	public record Basis(long treasuryMf, long rbuReserveMf, long operationalReserveMf, int runwayDays,
			long eligible, long rateMicros, long referenceMicros, Trend trend, long maxPerPersonMf, long priceAdjustedMf,
			long previousDailyMf, long rawDailyMf, long dailyMf, boolean boundedByFloor, boolean boundedByCeiling,
			boolean boundedByChange, boolean noBudget, String note) {

		public enum Trend {
			MAIS_VALIOSA, MENOS_VALIOSA, REFERENCIA
		}

		/** A vista que o painel e o histórico usam (nomes de API, em português). */
		public Map<String, Object> view() {
			Map<String, Object> view = new LinkedHashMap<>();
			view.put("cofreMf", treasuryMf);
			view.put("reservaRbuMf", rbuReserveMf);
			view.put("reservaOperacionalMf", operationalReserveMf);
			view.put("lastroDisponivelMf", Math.max(0, treasuryMf + rbuReserveMf - operationalReserveMf));
			view.put("horizonteDias", runwayDays);
			view.put("elegiveis", eligible);
			view.put("cotacaoMicros", rateMicros);
			view.put("cotacaoReferenciaMicros", referenceMicros);
			view.put("tendenciaCotacao", trend.name());
			view.put("tetoPorPessoaMf", maxPerPersonMf);
			view.put("ajustePorCotacaoMf", priceAdjustedMf);
			view.put("valorAnteriorMf", previousDailyMf);
			view.put("valorCalculadoMf", rawDailyMf);
			view.put("valorDiarioMf", dailyMf);
			view.put("limitadoPeloPiso", boundedByFloor);
			view.put("limitadoPeloTeto", boundedByCeiling);
			view.put("limitadoPelaVariacao", boundedByChange);
			view.put("semLastro", noBudget);
			view.put("nota", note);
			return view;
		}
	}

	public static Basis calculate(Inputs in, long previousDailyMf, RbuParams params) {
		return calculate(in.treasuryMf(), in.rbuReserveMf(), in.eligible(), in.rateMicros(), previousDailyMf, params);
	}

	/**
	 * @param previousDailyMf o valor que estava vigente (limite de variação; ausente = sem limite)
	 */
	public static Basis calculate(long treasuryMf, long rbuReserveMf, long eligible, long rateMicros,
			long previousDailyMf, RbuParams params) {
		long rate = Math.max(1, rateMicros);
		long ref = Math.max(1, REFERENCE_MICROS);
		Basis.Trend trend = rate > ref ? Basis.Trend.MAIS_VALIOSA : rate < ref ? Basis.Trend.MENOS_VALIOSA
			: Basis.Trend.REFERENCIA;
		long persons = Math.max(0, eligible);
		long usable = Math.max(0, treasuryMf) + Math.max(0, rbuReserveMf);
		long reserve = usable * params.reservePct() / 100;
		long available = Math.max(0, usable - reserve);

		if (persons == 0 || available == 0) {
			// Sem base elegível não há emissão: o dia fica pendente (o distribuidor registra o
			// INSUFFICIENT "sem base elegível" e a revisão automática não grava o piso). Sem lastro o
			// direito fica no piso, de novo só como referência — o distribuidor registra a falta.
			long daily = clamp(params.minDailyMf(), params);
			boolean noBudget = available == 0;
			String note = persons == 0 ? "Sem base elegível para dividir o lastro." : "Sem lastro disponível no cofre.";
			return new Basis(treasuryMf, rbuReserveMf, reserve, params.runwayDays(), persons, rate, ref, trend, 0, 0,
				previousDailyMf, daily, daily, true, false, false, noBudget, note);
		}

		long maxPerPerson = available / params.runwayDays() / persons;
		long priceAdjusted = priceAdjustment(maxPerPerson, rate, ref);
		long capped = Math.min(priceAdjusted, params.maxDailyMf());
		long raw = Math.max(params.minDailyMf(), capped);
		long lower = previousDailyMf <= 0 ? params.minDailyMf()
			: Math.max(params.minDailyMf(), previousDailyMf - previousDailyMf * params.maxChangePct() / 100);
		long upper = previousDailyMf <= 0 ? params.maxDailyMf()
			: Math.min(params.maxDailyMf(), previousDailyMf + previousDailyMf * params.maxChangePct() / 100);
		long daily = Math.max(lower, Math.min(raw, upper));
		boolean floor = daily == params.minDailyMf() && capped < params.minDailyMf();
		boolean ceiling = daily == params.maxDailyMf() && priceAdjusted > params.maxDailyMf();
		boolean changed = daily != raw;
		String note = note(trend, floor, ceiling, changed, maxPerPerson);
		return new Basis(treasuryMf, rbuReserveMf, reserve, params.runwayDays(), persons, rate, ref, trend, maxPerPerson,
			priceAdjusted, previousDailyMf, raw, daily, floor, ceiling, changed, false, note);
	}

	/**
	 * Recompara a faísca com a cotação de referência: a faísca vale {@code rate/ref} do que valia.
	 * O reajuste é o INVERSO — o RBU paga faíscas, e junto com elas a parte em reais do direito —
	 * limitado a 1× (não multiplica): com a faísca valendo o dobro, o mesmo direito continua
	 * comprando o mesmo (paga metade das faíscas); com a faísca valendo a metade, paga o dobro.
	 */
	static long priceAdjustment(long faiscasMf, long rateMicros, long refMicros) {
		if (faiscasMf <= 0) {
			return 0;
		}
		long rate = Math.max(1, rateMicros);
		long ref = Math.min(Math.max(1, refMicros), MAX_PRICE_MULTIPLIER);
		// faiscas * ref / rate, com multiplicação saturante e divisão inteira (piso).
		try {
			return Math.multiplyExact(faiscasMf, ref) / rate;
		}
		catch (ArithmeticException overflow) {
			return Long.MAX_VALUE;
		}
	}
	private static long clamp(long value, RbuParams params) {
		return Math.max(params.minDailyMf(), Math.min(value, params.maxDailyMf()));
	}

	private static String note(Basis.Trend trend, boolean floor, boolean ceiling, boolean changed,
			long maxPerPersonMf) {
		String base = switch (trend) {
			case MAIS_VALIOSA -> "Faísca acima da referência: o valor não sobe (a cotação só abaixa o direito).";
			case MENOS_VALIOSA -> "Faísca abaixo da referência: o valor sobe para manter o mesmo poder de compra.";
			case REFERENCIA -> "Faísca na referência: valor pelo lastro.";
		};
		if (floor) {
			return base + " Lastro por pessoa (" + fmt(maxPerPersonMf) + ") abaixo do piso; o dia fica pendente.";
		}
		if (ceiling) {
			return base + " Cálculo acima do teto configurado.";
		}
		return changed ? base + " Limitado pela variação máxima de um dia para o outro (sem pular)." : base;
	}

	static String fmt(long mf) {
		return java.math.BigDecimal.valueOf(mf, 3).stripTrailingZeros().toPlainString();
	}
}