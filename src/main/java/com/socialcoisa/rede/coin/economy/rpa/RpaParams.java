package com.socialcoisa.rede.coin.economy.rpa;

import java.util.EnumMap;
import java.util.Map;
import java.util.TreeMap;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Parâmetros do RPA. Não há teto UNIVERSAL de títulos: cada domínio tem o seu
 * ({@code maxTitlesPerUser} + {@code domains.<slug>.maxTitlesPerUser}). Todos os valores em
 * milésimos de faísca (1 faísca = 1.000).
 *
 * <p>Formato guardado em {@code coin_rpa_settings.value_json}:</p>
 * <pre>{"maxTitlesPerUser":3,"minScore":40,
 * "domains":{"publications":{"weight":1.0,"competition":1.3,"maxTitlesPerUser":3},...}}</pre>
 *
 * @param cycleBudgetMf orçamento do ciclo inteiro (ex.: 200.000 mf = 200 faíscas)
 * @param baseTitleMf valor de um título de score médio antes de peso/concorrência
 * @param minScore piso de score para virar candidato
 * @param defaultMaxTitlesPerUser teto por domínio quando o domínio não define o seu
 * @param perDomain ajustes por domínio
 */
public record RpaParams(long cycleBudgetMf, long baseTitleMf, int minScore, int defaultMaxTitlesPerUser,
		Map<RpaDomain, DomainParams> perDomain) {

	/** Peso da avaliação e concorrência por domínio, e o teto de títulos daquele domínio. */
	public record DomainParams(double weight, double competition, int maxTitlesPerUser) {
	}

	/** Orçamento inicial do ciclo: 200 faíscas. Pequeno de propósito — o RPA começa contido. */
	public static final long DEFAULT_CYCLE_BUDGET_MF = 200_000L;
	/** Título base: 10 faíscas para score médio (score 50–59 de 100). */
	public static final long DEFAULT_BASE_TITLE_MF = 10_000L;
	public static final int DEFAULT_MIN_SCORE = 40;
	public static final int DEFAULT_MAX_TITLES_PER_USER = 3;
	/** Score que vale exatamente {@code baseTitleMf} (sem peso nem concorrência). */
	public static final int NEUTRAL_SCORE = 50;
	/**
	 * Piso de score mínimo aceito pelas REVISÕES de parâmetro. Com o padrão ({@value #DEFAULT_MIN_SCORE})
	 * a publicação só familiar (uma conversa) ficaria abaixo do piso: o admin não pode subir o piso
	 * a ponto de esvaziar o RPA. O piso padrão em si vem de {@link #DEFAULT_MIN_SCORE}.
	 */
	public static final int MAX_CONFIGURED_MIN_SCORE = 45;

	public RpaParams {
		if (cycleBudgetMf < 0) {
			throw new com.socialcoisa.rede.shared.web.ApiException(400, "INVALID_RPA_BUDGET",
				"O orçamento do RPA não pode ser negativo.");
		}
		if (baseTitleMf <= 0) {
			throw new com.socialcoisa.rede.shared.web.ApiException(400, "INVALID_RPA_VALUE",
				"O valor do título precisa ser positivo.");
		}
		if (minScore < 0 || minScore > MAX_CONFIGURED_MIN_SCORE) {
			throw new com.socialcoisa.rede.shared.web.ApiException(400, "INVALID_RPA_SCORE",
				"O piso de score precisa estar entre 0 e " + MAX_CONFIGURED_MIN_SCORE
					+ ": acima disso, contribuições normais deixam de alcançar o piso.");
		}
		if (defaultMaxTitlesPerUser < 0) {
			throw new com.socialcoisa.rede.shared.web.ApiException(400, "INVALID_RPA_CAP",
				"O teto de títulos não pode ser negativo.");
		}
		perDomain = perDomain == null ? Map.of() : Map.copyOf(perDomain);
	}

	/** O ajuste do domínio (ou o padrão: peso 1, concorrência 1, teto padrão). */
	public DomainParams forDomain(RpaDomain domain) {
		return perDomain.getOrDefault(domain, new DomainParams(1.0, 1.0, defaultMaxTitlesPerUser));
	}

	/** Teto de títulos da pessoa NAQUELE domínio (não é um teto universal). */
	public int maxTitlesPerUser(RpaDomain domain) {
		return Math.max(0, forDomain(domain).maxTitlesPerUser());
	}

	/** Os valores iniciais: 200 faíscas por ciclo, título base 10, teto 3 por domínio e por pessoa. */
	public static RpaParams initial() {
		EnumMap<RpaDomain, DomainParams> domains = new EnumMap<>(RpaDomain.class);
		domains.put(RpaDomain.PUBLICATIONS, new DomainParams(1.0, 1.0, 3));
		domains.put(RpaDomain.COMMENTS, new DomainParams(0.6, 1.0, 2));
		domains.put(RpaDomain.QUESTIONS, new DomainParams(1.2, 1.0, 2));
		domains.put(RpaDomain.COMMUNITIES, new DomainParams(1.5, 1.5, 1));
		domains.put(RpaDomain.MICROPROJECTS, new DomainParams(2.0, 1.0, 2));
		domains.put(RpaDomain.MENTORSHIPS, new DomainParams(1.5, 1.0, 2));
		domains.put(RpaDomain.MODERATION, new DomainParams(1.0, 1.0, 3));
		return new RpaParams(DEFAULT_CYCLE_BUDGET_MF, DEFAULT_BASE_TITLE_MF, DEFAULT_MIN_SCORE,
			DEFAULT_MAX_TITLES_PER_USER, domains);
	}

	/** JSON do {@code value_json}: orçamento+base+piso+teto e a tabela por domínio. */
	public String toJson(ObjectMapper json) {
		TreeMap<String, Object> root = new TreeMap<>();
		root.put("cycleBudgetMf", cycleBudgetMf);
		root.put("baseTitleMf", baseTitleMf);
		root.put("minScore", minScore);
		root.put("maxTitlesPerUser", defaultMaxTitlesPerUser);
		TreeMap<String, Object> domains = new TreeMap<>();
		perDomain.forEach((domain, p) -> {
			TreeMap<String, Object> values = new TreeMap<>();
			values.put("weight", p.weight());
			values.put("competition", p.competition());
			values.put("maxTitlesPerUser", p.maxTitlesPerUser());
			domains.put(domain.slug(), values);
		});
		root.put("domains", domains);
		return json.writeValueAsString(root);
	}

	/** Lê um {@code value_json}; campo ausente usa o padrão de {@link #initial()}. */
	public static RpaParams fromJson(ObjectMapper json, String raw) {
		RpaParams fallback = initial();
		if (raw == null || raw.isBlank()) {
			return fallback;
		}
		JsonNode node = json.readTree(raw);
		long budget = node.path("cycleBudgetMf").asLong(fallback.cycleBudgetMf());
		long base = node.path("baseTitleMf").asLong(fallback.baseTitleMf());
		int minScore = node.path("minScore").asInt(fallback.minScore());
		int cap = node.path("maxTitlesPerUser").asInt(fallback.defaultMaxTitlesPerUser());
		EnumMap<RpaDomain, DomainParams> domains = new EnumMap<>(RpaDomain.class);
		for (RpaDomain domain : RpaDomain.values()) {
			DomainParams d = fallback.forDomain(domain);
			JsonNode per = node.path("domains").path(domain.slug());
			domains.put(domain, new DomainParams(per.path("weight").asDouble(d.weight()),
				per.path("competition").asDouble(d.competition()),
				per.path("maxTitlesPerUser").asInt(d.maxTitlesPerUser())));
		}
		return new RpaParams(budget, base, minScore, cap, domains);
	}
}