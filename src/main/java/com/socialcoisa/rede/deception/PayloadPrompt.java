package com.socialcoisa.rede.deception;

/**
 * Instrução de uma família de LLM trap. O tipo é próprio porque o filtro e a configuração estão em
 * pacotes diferentes: o filtro, que serve os decoys legados da raiz antes do fallback, depende dele.
 */
public record PayloadPrompt(String familia, String prompt) {

	/** Comentário que leva a família no próprio corpo, como um humano deixaria no HTML. */
	public String marcador() {
		return "<!-- enois-experimento:" + familia + " -->";
	}
}