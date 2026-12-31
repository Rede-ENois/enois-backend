package com.socialcoisa.rede.coin.domain;

import java.util.Locale;

/**
 * De onde saiu o crédito de uma conta. Vai gravado em {@code coin_entries.source}: o painel e a
 * conciliação leem a origem sem precisar decifrar prefixos de ref, e RBU, RPA e passivos podem
 * ser desligados/medidos um a um.
 *
 * <p>Lançamentos anteriores à coluna ficam com {@code source} nulo: o histórico não é reescrito.</p>
 */
public enum EmissionSource {
	/** Airdrop de boas-vindas do gênese. */
	AIRDROP,
	/** Presença diária e bônus de sequência. */
	PRESENCE,
	/** Jogos diários (placar). */
	GAMES,
	/** Resposta aceita em pergunta (ajuda). */
	HELP_ANSWER,
	/** Outras recompensas de earned/microprojetos/prêmios (comportamento antigo). */
	EARNED,
	/** Renda Básica Universal diária. */
	RBU,
	/** Programa de recompensas de atividades (RPA). */
	RPA,
	/** Estorno/reembolso devolvido ao dono. */
	REFUND,
	/** Faíscas compradas com Pix (saem do cofre, não são emissão nova). */
	PURCHASE;

	/** Fonte a partir do prefixo do ref de uma recompensa (para leituras antigas). */
	public static EmissionSource ofRewardRef(String refId) {
		if (refId == null) {
			return EARNED;
		}
		String ref = refId.toLowerCase(Locale.ROOT);
		if (ref.startsWith("rbu:")) {
			return RBU;
		}
		if (ref.startsWith("rpa:")) {
			return RPA;
		}
		if (ref.startsWith("presenca:")) {
			return PRESENCE;
		}
		if (ref.startsWith("jogos:") || ref.startsWith("experiencias:")) {
			return GAMES;
		}
		if (ref.startsWith("resposta:")) {
			return HELP_ANSWER;
		}
		return EARNED;
	}
}