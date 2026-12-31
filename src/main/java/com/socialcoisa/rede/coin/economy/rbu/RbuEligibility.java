package com.socialcoisa.rede.coin.economy.rbu;

/**
 * Por que alguém foi ou não pago no dia. É a política de elegibilidade do RBU, em um lugar só,
 * auditável e consultável pelo admin (a view do ciclo traz a contagem por situação).
 *
 * <p>O RBU é um DIREITO de quem participa: não depende de login, de presença nem de ação. As
 * exclusões não são punição — são contas que não podem usar a plataforma (suspensas, banidas)
 * ou que não existem mais. Suspensão e banimento NÃO confiscam nada: o saldo fica, o crédito do
 * período pausa e, tirada a sanção, o direito volta a contar do dia seguinte.</p>
 */
public enum RbuEligibility {
	/** Pago: conta de verdade, com identidade verificada e com o período considerando aberto. */
	ELIGIBLE,
	/** Abriu a conta no meio do período: quem chegou depois não recebe o que passou antes de existir. */
	CREATED_DURING_PERIOD,
	/** E-mail/identidade ainda não confirmados: a plataforma não faz login sem isso. */
	IDENTITY_UNVERIFIED,
	/** Suspensa: acesso bloqueado por temporada; o crédito pausa (sem confiscar saldo). */
	SUSPENDED,
	/** Banido (BAN ou PERMABAN): sem caminho de volta. O saldo não é tomado. */
	BANNED,
	/** Excluída pelo dono ou pela administração (perfil anonimizado): não há mais quem receba. */
	DELETED,
	/** Abaixo da idade mínima de conta do RBU (anti-conta-falsa; configuração, padrão 2 dias). */
	ACCOUNT_TOO_NEW,
	/** Não logou/esteve ativa no dia: o RBU só cai para quem apareceu. */
	INACTIVE;

	public boolean payable() {
		return this == ELIGIBLE;
	}
}