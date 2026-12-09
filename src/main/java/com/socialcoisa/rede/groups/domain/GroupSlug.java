package com.socialcoisa.rede.groups.domain;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import com.socialcoisa.rede.shared.text.SlugText;
import com.socialcoisa.rede.shared.text.TextNormalizer;

/**
 * O endereço do grupo a partir do nome.
 *
 * Acento vira letra (é → e) em vez de sumir: sem isso "Café & Cia" viraria "caf-cia", que não é o
 * nome de ninguém. O resultado é sempre minúsculo, com hífen no lugar do que não é letra ou número,
 * e nunca vazio — nome só de símbolos cai em "grupo". O teto é o da coluna (80), cortado sem deixar
 * hífen pendurado.
 */
public final class GroupSlug {

	private static final int MAX_LENGTH = 80;
	private static final String FALLBACK = "grupo";

	/**
	 * Palavras que são rotas fixas em {@code /groups/{slugOrId}}: um grupo com esse endereço ficaria
	 * escondido atrás da rota (o grupo chamado "Mine" virava a lista pessoal de quem abrisse).
	 */
	private static final Set<String> RESERVED = Set.of("mine");

	private static final Pattern NOT_SLUG = Pattern.compile("[^a-z0-9]+");

	private GroupSlug() {
	}

	/** O endereço colide com uma rota fixa e precisa de sufixo. */
	public static boolean isReserved(String slug) {
		return RESERVED.contains(slug);
	}

	public static String from(String name) {
		String slug = TextNormalizer.withoutMarks(
				Normalizer.normalize(name == null ? "" : name, Normalizer.Form.NFD).toLowerCase(Locale.ROOT))
			.replaceAll(NOT_SLUG.pattern(), "-");
		slug = SlugText.trimTrailingDashes(slug.startsWith("-") ? slug.substring(1) : slug);
		if (slug.isEmpty()) {
			return FALLBACK;
		}
		if (slug.length() > MAX_LENGTH) {
			slug = SlugText.trimTrailingDashes(slug.substring(0, MAX_LENGTH));
		}
		return slug;
	}
}
