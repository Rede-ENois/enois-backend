package com.socialcoisa.rede.shared.text;

/**
 * Formatação de slugs. Tira os hífens do fim SEGUINDO o texto (uma varredura), e não com um
 * regex sobre o valor: um slug de origem de usuário é o tipo de entrada que o CodeQL aponta
 * como custo quadrático de regex, e aqui o resultado é idêntico.
 */
public final class SlugText {

	private SlugText() {
	}

	/** Sem hífens no fim: "a-b---" vira "a-b". */
	public static String trimTrailingDashes(String slug) {
		if (slug == null) {
			return null;
		}
		int end = slug.length();
		while (end > 0 && slug.charAt(end - 1) == '-') {
			end--;
		}
		return slug.substring(0, end);
	}
}