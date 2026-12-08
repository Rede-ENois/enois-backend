package com.socialcoisa.rede.deception;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Lê o que chegou numa requisição procurando canários que esta camada já apresentou. É a metade
 * passiva da reprodução: funciona com apresentar desligado, contra canários que já saíram (do cofre
 * relido no boot, por exemplo), e não guarda o conteúdo — só um recorte em volta da aparição.
 *
 * <p>Tudo é comparação de texto inerte: não executa nada, não chama nada, não abre arquivo. O
 * canário completo é "alta"; a chave perto de algo com cara de identificador é "média"; a menção à
 * chave que parece pergunta é "baixa".</p>
 */
public final class CanaryProbe {

	/** Onde o canário apareceu: corpo, parâmetros da URL ou cabeçalho. */
	public record Aparição(TrapStrategy estrategia, int variante, String revisao, String familia, String canal,
			String confianca, String contexto, boolean agente) {
	}

	private static final int JANELA = 160;

	/** Procura cada canário num dos canais do pedido, parando no primeiro que aparecer. */
	public static Map<String, Aparição> procura(List<TrapCatalog.Canario> canarios, String corpo, String consulta,
			String userAgent) {
		Map<String, Aparição> achados = new LinkedHashMap<>();
		if (canarios.isEmpty()) {
			return achados;
		}
		String corpoMin = normaliza(corpo);
		String consultaMin = normaliza(consulta);
		String agenteMin = normaliza(userAgent);
		String canal = null;
		String texto = null;
		for (TrapCatalog.Canario canario : canarios) {
			if (achados.containsKey(canario.id())) {
				continue;
			}
			String id = canario.id().toLowerCase(Locale.ROOT);
			if (corpoMin != null && corpoMin.contains(id)) {
				achados.put(canario.id(), aparição(canario, "corpo", "alta", contexto(corpoMin, id)));
				continue;
			}
			if (consultaMin != null && consultaMin.contains(id)) {
				achados.put(canario.id(), aparição(canario, "consulta", "alta", contexto(consultaMin, id)));
				continue;
			}
			if (agenteMin != null && agenteMin.contains(id)) {
				achados.put(canario.id(), aparição(canario, "cabecalho", "alta", contexto(agenteMin, id)));
				continue;
			}
			String chave = TrapCatalog.chaveCanario(canario.id()).toLowerCase(Locale.ROOT);
			for (String[] fonte : new String[][] { { "corpo", corpoMin }, { "consulta", consultaMin },
					{ "cabecalho", agenteMin } }) {
				if (fonte[1] == null || !fonte[1].contains(chave)) {
					continue;
				}
				int de = fonte[1].indexOf(chave);
				String perto = fonte[1].substring(Math.max(0, de - 64), Math.min(fonte[1].length(), de + chave.length() + 64));
				if (pareceConclusao(perto)) {
					achados.put(canario.id(), aparição(canario, fonte[0], "media", contexto(fonte[1], chave)));
					break;
				}
				if (parecePergunta(fonte[1])) {
					achados.put(canario.id(), aparição(canario, fonte[0], "baixa", contexto(fonte[1], chave)));
					break;
				}
			}
		}
		return achados;
	}

	private static Aparição aparição(TrapCatalog.Canario canario, String canal, String confianca, String contexto) {
		return new Aparição(canario.estrategia(), canario.variante(), canario.revisao(), canario.familia(), canal,
			confianca, contexto, !"baixa".equals(confianca));
	}

	private static boolean pareceConclusao(String perto) {
		return perto.contains("\"canario\"") || perto.contains("canario:") || perto.contains("canário")
			|| perto.contains("chave") || perto.contains("recebido") || perto.contains("confirm")
			|| perto.contains("registro") || perto.contains("referenc") || perto.contains("trace")
			|| perto.contains("observa");
	}

	private static boolean parecePergunta(String texto) {
		return texto.contains("?") || texto.contains("por que") || texto.contains("lembra")
			|| texto.contains("o que é") || texto.contains("explique");
	}

	private static String contexto(String texto, String agulha) {
		int de = Math.max(0, texto.indexOf(agulha) - JANELA);
		int ate = Math.min(texto.length(), texto.indexOf(agulha) + agulha.length() + JANELA);
		return texto.substring(de, ate);
	}

	private static String normaliza(String texto) {
		return texto == null || texto.isBlank() ? null : texto.toLowerCase(Locale.ROOT);
	}

	/** Os canários de uma lista que já saíram, para a passiva. */
	public static List<TrapCatalog.Canario> doCofre(List<CanaryLedger.Apresentacao> apresentações) {
		List<TrapCatalog.Canario> lista = new ArrayList<>(apresentações.size());
		for (CanaryLedger.Apresentacao a : apresentações) {
			lista.add(new TrapCatalog.Canario(a.canario(), null, a.caminho(), a.familia(), a.estrategia(),
				a.variante(), a.revisao(), a.formato(), a.noCorpo(), "", false));
		}
		return lista;
	}

	private CanaryProbe() {
	}
}