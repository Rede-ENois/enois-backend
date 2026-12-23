package com.socialcoisa.rede.suggestions.domain;

/** Repositório público de destino da sugestão: quem sugere escolhe a área, o app roteia a issue. */
public enum SuggestionTarget {
	BACKEND,
	FRONTEND,
	DESIGN_SYSTEM,
	/** Suporte ao acesso (senha, e-mail, 2FA): o texto fica fora do repositório público. */
	SUPPORT;

	/**
	 * Somente os destinos públicos publicam pela API (token de serviço). O suporte abre pela tela,
	 * com o login do moderador: o texto nunca sai do repositório privado do time.
	 */
	public boolean publico() {
		return this != SUPPORT;
	}

	/** Formulário de issue (issue form) que o link pré-preenchido abre. */
	public String issueTemplate() {
		return this == BACKEND ? "bug.yml" : "sugestao.yml";
	}
}
