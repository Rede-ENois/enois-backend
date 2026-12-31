package com.socialcoisa.rede.traducao.domain;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Detecção determinística do idioma predominante de um texto (português, inglês ou espanhol).
 *
 * Não é um modelo: soma palavras funcionais e marcas ortográficas exclusivas de cada idioma depois
 * de tirar código, URLs, marcações e menções. Serve para decidir se o post precisa de tradução e
 * para mostrar o botão de traduzir; na dúvida devolve {@link #UNDETERMINED} e o front não oferece
 * tradução automática.
 */
public final class LanguageDetector {

	public static final String UNDETERMINED = "und";
	public static final String PORTUGUESE = "pt-BR";
	public static final String ENGLISH = "en";
	public static final String SPANISH = "es";

	private static final Pattern CODE_FENCE = Pattern.compile("(?s)```.*?```|~~~.*?~~~");
	private static final Pattern INLINE_CODE = Pattern.compile("`[^`\\n]*`");
	private static final Pattern URL = Pattern.compile("https?://\\S+|www\\.\\S+");
	private static final Pattern HTML_TAG = Pattern.compile("(?is)<[^>]+>");
	private static final Pattern MENTION = Pattern.compile("[@#][\\p{L}\\d_.-]+");
	private static final Pattern WORD = Pattern.compile("[\\p{L}]+");

	private static final Set<String> PT = Set.copyOf(List.of(
		"não", "nao", "você", "voce", "vocês", "voces", "uma", "umas", "uns", "com", "mais", "também",
		"tambem", "são", "sao", "estão", "estao", "muito", "muita", "muitos", "muitas", "isso", "isto",
		"aquilo", "dos", "das", "pelo", "pela", "pelos", "pelas", "então", "entao", "gente", "fazer",
		"feito", "faz", "fiz", "seu", "sua", "seus", "suas", "ele", "ela", "eles", "elas", "foi", "foram",
		"tem", "têm", "tem", "vai", "vão", "vao", "quando", "onde", "porque", "porquê", "tudo", "todo",
		"toda", "todos", "todas", "essa", "esse", "esses", "essas", "este", "esta", "estes", "estas",
		"obrigado", "obrigada", "olá", "ola", "oi", "bom", "boa", "tarde", "noite", "hoje", "agora",
		"depois", "antes", "aqui", "ali", "lá", "já", "ja", "só", "so", "até", "ate", "nunca", "sempre",
		"nada", "alguém", "ninguém", "coisa", "coisas", "trabalho", "projeto", "função", "funcao",
		"variável", "variavel", "usuário", "usuario", "publicação", "publicacao", "postagem", "linguagem",
		"programação", "programacao", "desenvolvimento", "falar", "pode", "podem", "quero", "quer",
		"preciso", "precisa", "vou", "estou", "estava", "estamos", "temos", "tenho", "sou", "dia",
		"código", "codigo", "exemplo", "aprender", "computador", "tutorial", "dica", "dicas"));

	private static final Set<String> EN = Set.copyOf(List.of(
		"the", "and", "you", "your", "yours", "that", "this", "these", "those", "with", "from", "not",
		"but", "for", "are", "was", "were", "will", "can", "could", "should", "would", "just", "about",
		"what", "when", "where", "which", "how", "they", "there", "been", "very", "more", "some", "into",
		"than", "then", "also", "people", "thing", "things", "make", "like", "have", "has", "had", "does",
		"did", "doing", "it", "is", "of", "to", "in", "on", "at", "be", "or", "an", "as", "by", "we",
		"our", "us", "my", "me", "he", "she", "his", "her", "its", "i", "am", "do", "if", "no", "so",
		"hello", "hi", "hey", "thanks", "thank", "good", "morning", "evening", "today", "now", "here",
		"work", "project", "code", "example", "learn", "learning", "talk", "speak", "write", "reading",
		"post", "posted", "user", "users", "language", "programming", "development", "tutorial", "tip",
		"tips", "computer", "function", "variable", "publication", "everyone", "world", "really",
		"because", "before", "after", "always", "never", "something", "anything", "everything", "nothing",
		"first", "second", "think", "know", "want", "need", "use", "using", "used", "way", "something"));

	private static final Set<String> ES = Set.copyOf(List.of(
		"el", "los", "las", "una", "unas", "unos", "del", "al", "es", "son", "están", "estan", "estoy",
		"estamos", "muy", "pero", "más", "mas", "también", "tambien", "cuando", "dónde", "donde",
		"porque", "entonces", "cosa", "cosas", "hacer", "hecho", "su", "sus", "tú", "tu", "él", "ella",
		"ellos", "ellas", "nosotros", "nosotras", "fue", "fueron", "tiene", "tienen", "va", "van", "hay",
		"sin", "entre", "cada", "otro", "otra", "otros", "otras", "nada", "siempre", "nunca", "hoy",
		"ahora", "después", "despues", "antes", "aquí", "aqui", "allá", "alla", "ya", "solo", "sólo",
		"hasta", "hola", "buenos", "buenas", "días", "dias", "tardes", "noches", "gracias", "trabajo",
		"proyecto", "función", "funcion", "variable", "ejemplo", "usuario", "usuarios", "publicación",
		"publicacion", "lenguaje", "programación", "programacion", "desarrollo", "hablar", "puede",
		"pueden", "quiero", "quiere", "necesito", "necesita", "voy", "tengo", "tenemos", "soy", "eres",
		"día", "mundo", "código", "codigo", "aprender", "computadora", "tutorial", "consejo", "consejos",
		"inglés", "ingles", "español", "espanol", "todos", "todas", "bien", "vale", "cómo", "como",
		"qué", "que", "quien", "quién", "poco", "mucho", "muchos", "muchas", "gracias", "por", "para",
		"con", "sin", "sobre", "entre", "hasta", "desde", "hacia", "según", "segun"));

	private static final Set<String> STRONG_PT = Set.copyOf(List.of("olá", "ola", "oi", "obrigado", "obrigada"));
	private static final Set<String> STRONG_EN = Set.copyOf(List.of("hello", "hi", "hey", "thanks", "thank"));
	private static final Set<String> STRONG_ES = Set.copyOf(List.of("hola", "gracias"));

	private LanguageDetector() {
	}

	public static String detect(String raw) {
		if (raw == null || raw.isBlank()) {
			return UNDETERMINED;
		}
		String text = CODE_FENCE.matcher(raw).replaceAll(" ");
		text = INLINE_CODE.matcher(text).replaceAll(" ");
		text = URL.matcher(text).replaceAll(" ");
		text = HTML_TAG.matcher(text).replaceAll(" ");
		text = MENTION.matcher(text).replaceAll(" ");
		String lower = text.toLowerCase(Locale.ROOT);

		int pt = countDiacritic(lower, "ã", "õ", "ç") * 2;
		int es = countDiacritic(lower, "ñ", "¿", "¡") * 2;
		if (lower.contains("ção") || lower.contains("ções")) {
			pt += 2;
		}
		if (lower.contains("ción") || lower.contains("ciones")) {
			es += 2;
		}

		int en = 0;
		int tokens = 0;
		Matcher words = WORD.matcher(lower);
		while (words.find()) {
			String word = words.group();
			tokens++;
			if (STRONG_PT.contains(word)) {
				pt += 2;
			}
			else if (PT.contains(word)) {
				pt++;
			}
			if (STRONG_EN.contains(word)) {
				en += 2;
			}
			else if (EN.contains(word)) {
				en++;
			}
			if (STRONG_ES.contains(word)) {
				es += 2;
			}
			else if (ES.contains(word)) {
				es++;
			}
		}
		if (tokens == 0) {
			return UNDETERMINED;
		}
		int best = Math.max(pt, Math.max(en, es));
		if (best < 2) {
			return UNDETERMINED;
		}
		int winners = (pt == best ? 1 : 0) + (en == best ? 1 : 0) + (es == best ? 1 : 0);
		if (winners != 1) {
			return UNDETERMINED;
		}
		if (pt == best) {
			return PORTUGUESE;
		}
		return en == best ? ENGLISH : SPANISH;
	}

	private static int countDiacritic(String text, String... marks) {
		int total = 0;
		for (String mark : marks) {
			int index = 0;
			while ((index = text.indexOf(mark, index)) >= 0) {
				total++;
				index += mark.length();
			}
		}
		return Math.min(total, 4);
	}
}
