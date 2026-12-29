package com.socialcoisa.rede.network.domain;

/**
 * Finalidade de um desafio assinado pelo dispositivo do navegador.
 *
 * <p>O propósito entra no payload canônico assinado e no registro do desafio: uma assinatura
 * colhida para registrar um dispositivo não serve para renovar credencial de outro nó, e vice-
 * versa. É a amarração que impede transformar uma prova de posse em outra operação.</p>
 */
public enum BrowserChallengePurpose {

	/** Prova de posse para criar um nó {@code BROWSER} vinculado à conta da sessão. */
	REGISTER,

	/** Prova de posse para emitir credencial curta nova para um nó {@code BROWSER} existente. */
	RENEW
}
