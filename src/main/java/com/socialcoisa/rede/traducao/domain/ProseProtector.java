package com.socialcoisa.rede.traducao.domain;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Separa o texto traduzível do que nunca pode ser traduzido.
 *
 * Blocos de código (Markdown ou HTML), código inline, URLs, menções, hashtags, figurinhas, HTML e
 * marcadores estruturais viram tokens opacos antes de sair para o motor de tradução. Depois que a
 * tradução volta, cada token tem de aparecer exatamente uma vez; se o motor sumir, duplicar ou
 * alterar um token, a restauração recusa o resultado em vez de entregar um post com código
 * corrompido. O trecho protegido volta byte a byte igual ao original.
 */
public final class ProseProtector {

	private static final Pattern PROTECTED = Pattern.compile(String.join("|",
		"(?s)```[^\\n]*\\n.*?```",
		"(?s)~~~[^\\n]*\\n.*?~~~",
		"(?s)```.*?```",
		"(?s)~~~.*?~~~",
		"(?ms)^[ \\t]{0,3}(?:```|~~~)[^\\n]*(?:\\n.*)?\\z",
		"(?is)<pre\\b[^>]*>.*?</pre\\s*>",
		"(?is)<code\\b[^>]*>.*?</code\\s*>",
		"(?is)<[^>]+>",
		"&[a-zA-Z#0-9]+;",
		"!?\\[[^\\]\\n]*\\]\\([^)\\s]+\\)",
		"https?://[^\\s<>\"']*[^\\s<>\".,;:!?)]",
		"www\\.[^\\s<>\"']*[^\\s<>\".,;:!?)]",
		"(?<![\\p{L}\\d_])[@#][\\p{L}\\d_.-]+",
		":[a-zA-Z0-9_+\\-]+:",
		"\\{\\{media:[^}]+\\}\\}",
		"(`+)[^`\\n]+?\\1",
		"(?m)^[ \\t]*(?:#{1,6}[ \\t]+|>[ \\t]?|[-*+][ \\t]+|\\d+[.)][ \\t]+)",
		"\\[\\[\\[\\d+]]]",
		"\\*\\*|~~|(?<![\\p{L}\\d])__|__(?![\\p{L}\\d])"
	));

	private static final Pattern PLACEHOLDER = Pattern.compile("\\[\\[\\[(\\d+)]]]");

	private ProseProtector() {
	}

	public static ProtectedText protect(String text) {
		if (text == null || text.isEmpty()) {
			return new ProtectedText("", List.of());
		}
		List<String> protectedValues = new ArrayList<>();
		StringBuilder out = new StringBuilder();
		Matcher matcher = PROTECTED.matcher(text);
		int last = 0;
		while (matcher.find()) {
			out.append(text, last, matcher.start());
			int index = protectedValues.size();
			protectedValues.add(matcher.group());
			out.append("[[[").append(index).append("]]]");
			last = matcher.end();
		}
		out.append(text, last, text.length());
		return new ProtectedText(out.toString(), List.copyOf(protectedValues));
	}

	/** Texto que pode ir ao motor: sobrou alguma letra fora dos tokens protegidos? */
	public static boolean hasTranslatableProse(String protectedText) {
		String withoutTokens = PLACEHOLDER.matcher(protectedText).replaceAll("");
		Matcher letters = Pattern.compile("\\p{L}").matcher(withoutTokens);
		return letters.find();
	}

	public record ProtectedText(String text, List<String> values) {

		/**
		 * Recoloca os trechos protegidos exatamente como estavam. Falha se algum token não voltou
		 * exatamente uma vez.
		 */
		public String restore(String translated) {
			if (values.isEmpty()) {
				return translated == null ? "" : translated;
			}
			String candidate = translated == null ? "" : translated;
			Matcher matcher = PLACEHOLDER.matcher(candidate);
			StringBuilder out = new StringBuilder();
			Set<Integer> seen = new HashSet<>();
			int last = 0;
			while (matcher.find()) {
				int index = Integer.parseInt(matcher.group(1));
				if (index < 0 || index >= values.size() || !seen.add(index)) {
					throw new IllegalStateException("Placeholder de tradução desconhecido ou duplicado.");
				}
				out.append(candidate, last, matcher.start());
				out.append(values.get(index));
				last = matcher.end();
			}
			if (seen.size() != values.size()) {
				throw new IllegalStateException("A tradução perdeu um trecho protegido.");
			}
			out.append(candidate, last, candidate.length());
			return out.toString();
		}
	}
}
