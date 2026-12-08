package com.socialcoisa.rede.shared.text;


import java.text.Normalizer;
import java.util.regex.Pattern;

/**
 * Normalizações de texto que entram por campos de usuário (nomes, rótulos de arquivo importado).
 *
 * <p>A regex só roda num pedaço curto do texto: longe do usuário o que uma entrada escolhida
 * para custar CPU pode ocupar — e o resultado é o mesmo, porque uma marca combinante enorme é
 * tudo que essa remoção fazia. A primeira passagem (a decomposição NFD) não leva regex.</p>
 */
public final class TextNormalizer {

	/** Pedaço passado ao regex: nomes e rótulos reais têm dezenas de caracteres. */
	static final int CHUNK = 512;

	private static final Pattern MARKS = Pattern.compile("\\p{M}+");

	private TextNormalizer() {
	}

	/**
	 * Valor sem as marcas combinantes (acentos decompostos), processando o texto normalizado em
	 * pedaços. A NFD põe a marca logo depois da letra, então o pedaço seguinte começa na marca.
	 */
	public static String withoutMarks(String value) {
		if (value == null) {
			return "";
		}
		String normalized = Normalizer.normalize(value, Normalizer.Form.NFD);
		if (normalized.length() <= CHUNK) {
			return MARKS.matcher(normalized).replaceAll("");
		}
		StringBuilder out = new StringBuilder(normalized.length());
		for (int start = 0; start < normalized.length(); start += CHUNK) {
			out.append(MARKS.matcher(normalized.substring(start, Math.min(start + CHUNK, normalized.length())))
				.replaceAll(""));
		}
		return out.toString();
	}
}