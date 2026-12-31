package com.socialcoisa.rede.preferences.application;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.socialcoisa.rede.preferences.application.port.out.UserPreferenceRepository;
import com.socialcoisa.rede.preferences.domain.ContentTaxonomy;
import com.socialcoisa.rede.preferences.domain.UserPreference;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Os três controles de personalização — com efeitos DISTINTOS (diretriz da dona):
 *
 * 1. likedTopics ("O que quero ver"): AUMENTA A PRIORIDADE nas recomendações. Nunca elimina
 *    o resto do feed — uma configuração vazia é o comportamento padrão.
 * 2. blockedTopics ("Assuntos que não gosto"): FILTRA posts classificados com o assunto nas
 *    superfícies definidas. Não é censura: a publicação continua no ar para as outras pessoas
 *    e acessível por link direto. Post SEM tópico nunca é bloqueado.
 * 3. disabledModules ("O que não quero ver"): desativa módulos na experiência pessoal.
 *    Nunca apaga dados; EVENTS desativado desativa também o "Acontecendo agora".
 *
 * Fonte única de verdade: esta tabela no backend, aplicada consistentemente em todas as
 * superfícies (menu, notificações, cards, recomendações).
 */
@Service
public class PersonalizationService {

	private final UserPreferenceRepository repository;
	private final Clock clock;

	public PersonalizationService(UserPreferenceRepository repository, Clock clock) {
		this.repository = repository;
		this.clock = clock;
	}

	public record Personalization(List<String> likedTopics, List<String> blockedTopics,
			List<String> disabledModules, boolean nightRestReminder, LocalDate nightRestDismissedOn,
			boolean liteMode, boolean batataMode, boolean hideReposts, boolean whatsNewEnabled,
			String whatsNewLastSeen, String preferredLocale, boolean autoTranslatePosts) {
	}

	public Personalization of(String userId) {
		return repository.find(userId)
			.map(p -> new Personalization(parse(p.likedTopics()), parse(p.blockedTopics()),
				parse(p.disabledModules()), p.nightRestReminder(), p.nightRestDismissedOn(),
				p.liteMode(), p.batataMode(), p.hideReposts(), p.whatsNewEnabled(), p.whatsNewLastSeen(),
				p.preferredLocale(), p.autoTranslatePosts()))
			.orElseGet(() -> new Personalization(List.of(), List.of(), List.of(), true, null, false, false, false, false, null, null, false));
	}

	public Personalization update(String userId, List<String> likedTopics, List<String> blockedTopics,
			List<String> disabledModules, Boolean nightRestReminder, Boolean liteMode, Boolean batataMode) {
		return update(userId, likedTopics, blockedTopics, disabledModules, nightRestReminder, liteMode, batataMode, null, null, null, null);
	}

	public Personalization update(String userId, List<String> likedTopics, List<String> blockedTopics,
			List<String> disabledModules, Boolean nightRestReminder, Boolean liteMode, Boolean batataMode,
			Boolean whatsNewEnabled) {
		return update(userId, likedTopics, blockedTopics, disabledModules, nightRestReminder, liteMode, batataMode, whatsNewEnabled, null, null, null);
	}

	public Personalization update(String userId, List<String> likedTopics, List<String> blockedTopics,
			List<String> disabledModules, Boolean nightRestReminder, Boolean liteMode, Boolean batataMode,
			Boolean whatsNewEnabled, Boolean hideReposts) {
		return update(userId, likedTopics, blockedTopics, disabledModules, nightRestReminder, liteMode, batataMode, whatsNewEnabled, hideReposts, null, null);
	}

	/**
	 * Atualização parcial: cada lista é validada item a item contra a taxonomia/módulos reais
	 * (valor desconhecido é recusa, não silêncio), deduplicada e gravada. Listas nulas ou
	 * vazias = volta ao padrão. O tema da conta é preservado.
	 */
	public Personalization update(String userId, List<String> likedTopics, List<String> blockedTopics,
			List<String> disabledModules, Boolean nightRestReminder, Boolean liteMode, Boolean batataMode,
			Boolean whatsNewEnabled, Boolean hideReposts, String preferredLocale, Boolean autoTranslatePosts) {
		UserPreference existing = repository.find(userId).orElse(null);
		String liked = validateAndJoin(likedTopics, ContentTaxonomy.TOPIC_SET, "assunto");
		String blocked = validateAndJoin(blockedTopics, ContentTaxonomy.TOPIC_SET, "assunto");
		String modules = validateAndJoin(disabledModules, ContentTaxonomy.MODULE_SET, "módulo");
		// Um assunto não pode estar em "quero ver" e "não gosto" ao mesmo tempo: a dupla
		// configuração conflitante só criaria comportamento indefinido nos feeds.
		Set<String> likedSet = Set.copyOf(parse(liked));
		for (String topic : parse(blocked)) {
			if (likedSet.contains(topic)) {
				throw new ApiException(409, "CONFLICTING_PREFERENCE",
					"\"" + topic + "\" não pode estar em \"quero ver\" e em \"não gosto\" ao mesmo tempo.");
			}
		}
		boolean reminder = nightRestReminder != null ? nightRestReminder
			: (existing == null || existing.nightRestReminder());
		boolean lite = liteMode != null ? liteMode : (existing != null && existing.liteMode());
		// BATATA e um modo de apresentacao independente: ligar ou desligar um nao mexe no outro
		// (o cliente e que trata BATATA como lite ligado na hora de escolher os efeitos).
		boolean batata = batataMode != null ? batataMode : (existing != null && existing.batataMode());
		// "O que há de novo" é opt-in: sem preferência gravada, fica desligado.
		boolean whatsNew = whatsNewEnabled != null ? whatsNewEnabled : (existing != null && existing.whatsNewEnabled());
		// Nulo = não altera: o padrão (sem preferência gravada) é mostrar reposts.
		boolean hide = hideReposts != null ? hideReposts : (existing != null && existing.hideReposts());
		String locale = preferredLocale == null ? (existing == null ? null : existing.preferredLocale())
			: normalizeLocale(preferredLocale);
		boolean autoTranslate = autoTranslatePosts != null ? autoTranslatePosts
			: (existing != null && existing.autoTranslatePosts());
		repository.save(new UserPreference(userId,
			existing == null ? null : existing.themeId(), liked, blocked, modules, reminder,
			existing == null ? null : existing.nightRestDismissedOn(), lite, batata, hide, whatsNew,
			existing == null ? null : existing.whatsNewLastSeen(), locale, autoTranslate, clock.instant()));
		return of(userId);
	}

	/** Normaliza o idioma da conta; vazio limpa a escolha (volta a detectar no aparelho). */
	private static String normalizeLocale(String locale) {
		if (locale == null || locale.isBlank()) {
			return null;
		}
		String normalized = locale.trim().replace('_', '-');
		if (normalized.equalsIgnoreCase("pt") || normalized.equalsIgnoreCase("pt-BR")) {
			return "pt-BR";
		}
		if (normalized.equalsIgnoreCase("en") || normalized.equalsIgnoreCase("en-US")
				|| normalized.equalsIgnoreCase("en-GB")) {
			return "en";
		}
		if (normalized.equalsIgnoreCase("es") || normalized.equalsIgnoreCase("es-ES")) {
			return "es";
		}
		throw new ApiException(400, "INVALID_LOCALE",
			"Idioma não suportado. Use pt-BR, en ou es.");
	}

	/**
	 * Marca o lembrete da madrugada como visto NESTA noite. A data vem do relógio do aparelho
	 * (é ele que define a janela 00:00–04:59); comparar a data no cliente faz o popup voltar
	 * sozinho na meia-noite seguinte, sem job de reset. Formato inválido é recusado; data no
	 * futuro não é problema — só afeta a própria pessoa.
	 */
	public Personalization dismissNightRest(String userId, String night) {
		LocalDate date;
		try {
			date = LocalDate.parse(night == null ? "" : night.trim());
		}
		catch (DateTimeParseException invalid) {
			throw new ApiException(400, "INVALID_NIGHT",
				"Informe a noite no formato AAAA-MM-DD (relógio do aparelho).");
		}
		UserPreference existing = repository.find(userId).orElse(null);
		repository.save(new UserPreference(userId,
			existing == null ? null : existing.themeId(),
			existing == null ? null : existing.likedTopics(),
			existing == null ? null : existing.blockedTopics(),
			existing == null ? null : existing.disabledModules(),
			existing == null || existing.nightRestReminder(), date,
			existing != null && existing.liteMode(), existing != null && existing.batataMode(),
			existing != null && existing.hideReposts(),
			existing != null && existing.whatsNewEnabled(),
			existing == null ? null : existing.whatsNewLastSeen(),
			existing == null ? null : existing.preferredLocale(),
			existing != null && existing.autoTranslatePosts(),
			clock.instant()));
		return of(userId);
	}

	/**
	 * Marca a versão das novidades como vista pelo usuário na conta.
	 * O valor fica salvo no banco e acompanha o perfil em qualquer dispositivo ou navegador.
	 */
	public Personalization dismissWhatsNew(String userId, String version) {
		if (version == null || version.isBlank()) {
			throw new ApiException(400, "INVALID_VERSION", "Informe a versão da novidade.");
		}
		String cleanVersion = version.trim();
		if (cleanVersion.length() > 64) {
			cleanVersion = cleanVersion.substring(0, 64);
		}
		UserPreference existing = repository.find(userId).orElse(null);
		repository.save(new UserPreference(userId,
			existing == null ? null : existing.themeId(),
			existing == null ? null : existing.likedTopics(),
			existing == null ? null : existing.blockedTopics(),
			existing == null ? null : existing.disabledModules(),
			existing == null || existing.nightRestReminder(),
			existing == null ? null : existing.nightRestDismissedOn(),
			existing != null && existing.liteMode(), existing != null && existing.batataMode(),
			existing != null && existing.hideReposts(),
			existing != null && existing.whatsNewEnabled(),
			cleanVersion,
			existing == null ? null : existing.preferredLocale(),
			existing != null && existing.autoTranslatePosts(),
			clock.instant()));
		return of(userId);
	}

	private String validateAndJoin(List<String> values, Set<String> allowed, String kind) {
		if (values == null || values.isEmpty()) {
			return null;
		}
		Set<String> deduped = new LinkedHashSet<>();
		for (String value : values) {
			String normalized = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
			if (normalized.isEmpty()) {
				continue;
			}
			if (!allowed.contains(normalized)) {
				throw new ApiException(400, "INVALID_" + kind.toUpperCase(Locale.ROOT),
					"Valor desconhecido para " + kind + ": " + normalized);
			}
			deduped.add(normalized);
		}
		return deduped.isEmpty() ? null : String.join(",", deduped);
	}

	private List<String> parse(String csv) {
		if (csv == null || csv.isBlank()) {
			return List.of();
		}
		List<String> items = new ArrayList<>();
		for (String item : csv.split(",")) {
			if (!item.isBlank()) {
				items.add(item.trim());
			}
		}
		return List.copyOf(items);
	}
}
