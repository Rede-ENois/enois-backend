package com.socialcoisa.rede.suggestions.domain;

/**
 * PENDING espera um moderador; PUBLISHED já virou issue pública; REJECTED nunca sai do app.
 *
 * PUBLISHED com {@code handedOffAt} preenchido é a entrega pela tela de issue nova: o moderador
 * abriu o formulário privado com o próprio login, então não existe link de issue no app. O
 * {@code githubIssueUrl} nulo sozinho não diz isso, porque é também o estado de uma publicação
 * pela API ainda não confirmada.
 */
public enum SuggestionStatus {
	PENDING,
	PUBLISHED,
	REJECTED
}
