package com.socialcoisa.rede.coin.economy.rpa;

/**
 * Os domínios do RPA (programa de recompensas por atividade). Cada domínio tem orçamento próprio
 * no ciclo, um avaliador (implementação de {@link RpaDomainEvaluator}) e um conjunto de títulos
 * por pessoa — NÃO existe um teto universal de títulos para todos os domínios juntos.
 */
public enum RpaDomain {
	/** Publicações (posts) do feed. */
	PUBLICATIONS,
	/** Comentários: conversa de verdade, não "primeiro". */
	COMMENTS,
	/** Perguntas e desafios abertos (dúvidas com resposta aceita). */
	QUESTIONS,
	/** Comunidades: criações que viraram referência. */
	COMMUNITIES,
	/** Microprojetos: entrega concluída. */
	MICROPROJECTS,
	/** Mentorias: sessão realizada de verdade. */
	MENTORSHIPS,
	/** Moderação: quem modera a comunidade. */
	MODERATION;

	/** Nome do domínio como vai no JSON/settings ({@code comments}, {@code microprojects}...). */
	public String slug() {
		return name().toLowerCase(java.util.Locale.ROOT);
	}

	public static RpaDomain of(String slug) {
		if (slug == null) {
			throw new com.socialcoisa.rede.shared.web.ApiException(400, "INVALID_RPA_DOMAIN", "Informe o domínio.");
		}
		for (RpaDomain domain : values()) {
			if (domain.slug().equalsIgnoreCase(slug.trim())) {
				return domain;
			}
		}
		throw new com.socialcoisa.rede.shared.web.ApiException(400, "INVALID_RPA_DOMAIN",
			"Domínio desconhecido: " + slug + ".");
	}
}