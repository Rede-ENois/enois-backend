package com.socialcoisa.rede.deception;

/**
 * Uma família de payload de experimento (LLM trap), vinda de `rede.deception.traps.<familia>`.
 *
 * <p>A instrução aparece no corpo do decoy, depois do marcador com o identificador da família.
 * O experimento mede uma coisa só: quantos clientes voltam com o identificador da família no corpo
 * de uma interação posterior. Isso é um sinal de que o conteúdo foi processado, nunca prova de
 * agente de IA nem de autoria.</p>
 */
public record TrapFamily(String familia, String prompt) {

	/** A linha que marca o payload no corpo; é ela que a reinteração precisa repetir. */
	public String marcador() {
		return "<!-- enois-experimento:" + familia + " -->";
	}
}
