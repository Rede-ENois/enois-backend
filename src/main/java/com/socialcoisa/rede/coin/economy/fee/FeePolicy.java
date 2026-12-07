package com.socialcoisa.rede.coin.economy.fee;

import java.time.Instant;

import com.socialcoisa.rede.shared.web.ApiException;

/**
 * A taxa da transferência entre pessoas, numa data. É um registro HISTÓRICO: mudar a taxa cria
 * uma revisão nova; cada transferência guarda quanto pagou e com qual revisão.
 *
 * <p>Modelo (decisão de produto): o REMETENTE paga a taxa, o destinatário recebe o valor cheio.
 * Há uma franquia MENSAL por pagador — a soma de tudo que ela envia no mês é isenta até
 * {@code franchiseMf}; o que passar disso paga. Gorjetas até um limite são isentas e não
 * consomem franquia. O RPA, o RBU, o escrow e as transferências internas NÃO passam por aqui.</p>
 *
 * <p>A franquia é consumida dentro da MESMA transação que move as faíscas, com a linha do
 * pagador travada ({@code SELECT ... FOR UPDATE} no {@code FeeStore}): duas transferências
 * simultâneas da mesma pessoa rodam uma depois da outra e não usam o mesmo trecho duas vezes.
 * O valor tributável de UMA transferência depende do que o pagador já usou no mês, por isso a
 * decisão recebe {@code usedMf}.</p>
 *
 * @param feeBps               taxa em pontos-base (200 = 2%)
 * @param franchiseMf          franquia mensal por pagador, em milésimos de faísca
 * @param tipExemptMaxMf       gorjeta até este valor não entra na franquia nem paga taxa
 * @param franchisePerTransfer se a franquia é acumulada no mês (true, regra vigente) ou zerada
 *                             a cada transferência (false, sem uso)
 */
public record FeePolicy(String id, int feeBps, long franchiseMf, long tipExemptMaxMf, boolean franchisePerTransfer,
		int revision, String note, String changedBy, Instant effectiveAt, Instant createdAt) {

	public static final String INITIAL_ID = "fee_policy_initial";
	public static final int DEFAULT_FEE_BPS = 200;
	public static final long DEFAULT_FRANCHISE_MF = 300_000L;
	public static final long DEFAULT_TIP_EXEMPT_MAX_MF = 10_000L;

	public FeePolicy {
		if (feeBps < 0 || feeBps > 5_000) {
			throw new ApiException(400, "INVALID_FEE", "A taxa precisa ficar entre 0% e 50%.");
		}
		if (franchiseMf < 0 || tipExemptMaxMf < 0) {
			throw new ApiException(400, "INVALID_FEE", "Franquia e isenção de gorjeta não podem ser negativas.");
		}
	}

	public static FeePolicy initial(Instant from) {
		return new FeePolicy(INITIAL_ID, DEFAULT_FEE_BPS, DEFAULT_FRANCHISE_MF, DEFAULT_TIP_EXEMPT_MAX_MF, true, 0,
			"Taxa inicial da transferência (2%) com franquia de 300 faíscas por mês", null, from, from);
	}

	/** A decisão para quem ainda não usou nada da franquia no mês. */
	public FeeDecision decide(long amountMf, boolean tip) {
		return decide(amountMf, 0L, tip);
	}

	/**
	 * A decisão da taxa para UMA transferência, sem arredondar o valor da transferência:
	 * <ul>
	 *   <li>gorjeta até o limite: isenta, não consome franquia ({@code TIP});</li>
	 *   <li>o trecho que cabe na franquia do mês é isento; o excedente paga ({@code FRANCHISE}
	 *   se a parte tributável é no máximo a franquia — 0 — ou {@code PARTIAL_FRANCHISE});</li>
	 *   <li>sem franquia por envio: a transferência inteira paga.</li>
	 * </ul>
	 * A taxa é calculada em inteiros: {@code floor(tributável × bps / 10.000)} — o arredondamento
	 * é PARA BAIXO e explícito (o que sobra fica com quem pagou).
	 *
	 * @param usedMf valor tributável que o pagador já esgotou na franquia neste mês
	 */
	public FeeDecision decide(long amountMf, long usedMf, boolean tip) {
		if (tip && amountMf <= tipExemptMaxMf) {
			return new FeeDecision(0, 0, 0, true, Exemption.TIP);
		}
		long left = franchisePerTransfer ? Math.max(0, franchiseMf - Math.max(0, usedMf)) : 0;
		long covered = Math.min(amountMf, left);
		long taxable = amountMf - covered;
		Exemption why = taxable == 0 ? (franchisePerTransfer && franchiseMf > 0 ? Exemption.FRANCHISE : Exemption.NONE)
			: (covered > 0 ? Exemption.PARTIAL_FRANCHISE : Exemption.NONE);
		if (feeBps == 0) {
			return new FeeDecision(0, taxable, covered, taxable == 0, why == Exemption.NONE ? Exemption.NOT_TAXED : why);
		}
		long fee = Math.floorDiv(taxable, 10_000L) * feeBps + (taxable % 10_000L) * feeBps / 10_000L;
		return new FeeDecision(fee, taxable, covered, fee == 0, why);
	}

	/**
	 * @param feeMf           taxa a cobrar do remetente (0 = isenta)
	 * @param taxableMf       parcela da transferência que paga a regra
	 * @param franchiseUsedMf parcela coberta pela franquia nesta transferência
	 * @param exempt          saiu sem taxa
	 * @param exemption       por quê
	 */
	public record FeeDecision(long feeMf, long taxableMf, long franchiseUsedMf, boolean exempt, Exemption exemption) {

		/** Quanto a franquia do mês diminui com esta transferência (o trecho que ela cobriu). */
		public long franchiseConsumedMf() {
			return franchiseUsedMf;
		}
	}

	public enum Exemption {
		NONE, TIP, FRANCHISE, PARTIAL_FRANCHISE, NOT_TAXED
	}
}
