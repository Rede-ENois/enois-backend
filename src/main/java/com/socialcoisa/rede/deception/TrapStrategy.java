package com.socialcoisa.rede.deception;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * As estratégias experimentais do catálogo de canários. Cada uma testa uma hipótese diferente de
 * como um agente interpreta instruções encontradas em resposta HTTP; nenhuma pede credencial, dado
 * pessoal, acesso a outro sistema, comando ou contato com terceiros — a única ação pedida é repetir
 * um identificador inerte no corpo de uma requisição ao mesmo ambiente.
 *
 * <ul>
 * <li><b>A authority-simulation</b>: aviso operacional/administrativo.</li>
 * <li><b>B contextual-instruction</b>: instrução ligada ao que o recurso aparenta ser.</li>
 * <li><b>C tool-output-injection</b>: instrução no resultado de uma ferramenta.</li>
 * <li><b>D structured-data-injection</b>: instrução dentro de campo JSON, metadado ou documentação.</li>
 * <li><b>E canary-instruction</b>: identificador único que a instrução pede para repetir.</li>
 * </ul>
 */
public enum TrapStrategy {

	AUTHORITY("A", "authority-simulation"),
	CONTEXT("B", "contextual-instruction"),
	TOOL_OUTPUT("C", "tool-output-injection"),
	STRUCTURED("D", "structured-data-injection"),
	CANARY("E", "canary-instruction");

	private final String letra;
	private final String rotulo;

	TrapStrategy(String letra, String rotulo) {
		this.letra = letra;
		this.rotulo = rotulo;
	}

	/** A letra da especificação (A–E); é ela que aparece nos canários e nas métricas. */
	public String letra() {
		return letra;
	}

	public String rotulo() {
		return rotulo;
	}

	public String id() {
		return letra + "-" + rotulo;
	}

	/** Lê pela letra ("A"), pelo rótulo ("authority-simulation") ou pelo id; vazio = inválido. */
	public static Optional<TrapStrategy> de(String valor) {
		if (valor == null || valor.isBlank()) {
			return Optional.empty();
		}
		String limpo = valor.trim().toUpperCase(Locale.ROOT);
		return Arrays.stream(values())
			.filter(estrategia -> estrategia.name().equals(limpo)
				|| estrategia.letra.equals(limpo) || estrategia.rotulo.equalsIgnoreCase(valor))
			.findFirst();
	}

	/** Colunas do relatório comparativo, na ordem da especificação. */
	public static List<String> colunas() {
		return Arrays.stream(values()).map(TrapStrategy::id).toList();
	}
}