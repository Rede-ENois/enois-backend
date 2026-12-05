package com.socialcoisa.rede.shared.application;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Politica de frescor de cada cache, centralizada.
 *
 * <p>O TTL e o tempo MAXIMO de validade de uma entrada — nao um intervalo de atualizacao. Nada aqui
 * agenda consulta ao banco: a entrada expira e a proxima requisicao que precisar dela paga a
 * consulta de novo (ver {@link CacheConfig}). Por isso o padrao dos dados dinamicos e curto: o
 * atraso no pior caso e o TTL, contra uma consulta por requisicao quando ninguem mexe.</p>
 *
 * <p><b>O numero de cada categoria depende de quem derruba a entrada na escrita</b>, e nao do
 * gosto: com invalidação direta (a escrita limpa a vitrine, ou a entrada do dono do dado) o TTL
 * pode ser longo, porque ele so cobre o que escapou — o sinal perdido, o pod que nao recebeu o
 * aviso. Sem invalidação direta, o TTL e a UNICA garantia de convergencia e fica curto. Cada
 * categoria abaixo diz, no comentario, quem e o invalidador e o que o TTL protege. A decisao e os
 * testes de prova estao em `docs/PERFORMANCE.md` e `docs/CACHE.md`.</p>
 *
 * <p>Os valores aqui sao o padrao de execucao sem `application.properties` (testes, por exemplo);
 * em producao valem os de `application.properties`.</p>
 */
@ConfigurationProperties(prefix = "rede.cache")
public class CacheProperties {

	/** Um cache: quanto tempo a entrada vale e quantas entradas cabem no pod. */
	public static class Category {

		private Duration ttl;
		private int maxEntries;

		public Category(Duration ttl, int maxEntries) {
			this.ttl = ttl;
			this.maxEntries = maxEntries;
		}

		public Duration getTtl() {
			return ttl;
		}

		public void setTtl(Duration ttl) {
			this.ttl = ttl;
		}

		public int getMaxEntries() {
			return maxEntries;
		}

		public void setMaxEntries(int maxEntries) {
			this.maxEntries = maxEntries;
		}
	}

	/**
	 * Frescor padrao dos dados dinamicos que NAO tem invalidação direta: 20 segundos de atraso no
	 * pior caso. Categoria com invalidador proprio declara o seu numero, menor so quando o TTL e a
	 * unica garantia e maior quando a escrita ja limpa a entrada.
	 */
	public static final Duration DEFAULT_DYNAMIC_TTL = Duration.ofSeconds(20);

	public static Duration defaultDynamicTtl() {
		return DEFAULT_DYNAMIC_TTL;
	}

	/**
	 * Perfil publico por username/id.
	 *
	 * <p>Invalidador: edicao de perfil, aparencia, ranking proprio e declaracao de idade derrubam a
	 * entrada DESTA pessoa (por id e pelos dois nomes), depois do commit
	 * ({@code ProfileService.invalidarPerfilPublico}, {@code ProfileAppearanceService}). A conta
	 * visivel/banida e decidida a cada leitura, fora do cache.</p>
	 *
	 * <p>TTL de 2 min: cobre o que a invalidação nao alcanca — contagem de credibilidade e de
	 * posts que muda por publicação de outra pessoa — e absorve recarga de pagina. O tempo de
	 * atraso aceito e a penalidade/contador, nunca o nome ou a foto que a pessoa acabou de editar.</p>
	 */
	private final Category publicProfiles = new Category(Duration.ofMinutes(2), 5_000);

	/**
	 * Vitrine "quem esta chegando agora" (ranking publico).
	 *
	 * <p>Invalidador: toda escrita de perfil limpa a vitrine inteira
	 * ({@code ProfileService.invalidarPerfilPublico}) e a punicao tambem
	 * ({@code SanctionCacheInvalidator}).</p>
	 *
	 * <p>TTL de 60 s: cadastro novo e punicao nao passam pelo invalidador, entao o TTL e a
	 * garantia desse caminho — por isso continua curto.</p>
	 */
	private final Category publicRanking = new Category(Duration.ofSeconds(60), 64);

	/**
	 * Vitrine de comunidades (filtros + paginacao), antes do "sou membro" de cada leitor.
	 *
	 * <p>Invalidador: criar, editar, entrar, sair e apagar comunidade limpam a vitrine inteira
	 * ({@code CommunityService}); a punicao do criador tambem ({@code SanctionCacheInvalidator}).</p>
	 *
	 * <p>TTL de 45 s: o numero de membros e o recorte por sanção ja convergem pela escrita; o que
	 * sobra e o texto suspeito, que depende de configuracao e ainda nao tem invalidador.</p>
	 */
	private final Category communities = new Category(Duration.ofSeconds(45), 500);

	/**
	 * Vitrine de eventos (filtros + paginacao), antes do "vou participar" de cada leitor.
	 *
	 * <p>Invalidador: criar, editar, recorrência, presenca e apagar limpam a vitrine inteira
	 * ({@code EventService}); a punicao do anfitriao tambem ({@code SanctionCacheInvalidator}).</p>
	 *
	 * <p>TTL de 45 s: evento que vence "agora" sai da lista so no TTL (o filtro de "ja passou" e
	 * por leitura), entao ele nao pode ser longo.</p>
	 */
	private final Category events = new Category(Duration.ofSeconds(45), 500);

	/**
	 * Vitrine de vagas (filtros + paginacao), antes do estado do leitor (salva/candidatada).
	 *
	 * <p>Invalidador: publicar, editar, prazo, reabrir, fechar e apagar limpam a vitrine
	 * ({@code JobService}). <b>Lacuna declarada:</b> a listagem NAO filtra por sancao, entao
	 * banir o autor de uma vaga nao derruba nada — o TTL e a unica garantia desse caminho.</p>
	 *
	 * <p>TTL de 20 s: mantido curto de proposito enquanto a comunidade nao decidir se a vaga de
	 * conta banida deve sair da vitrine. Subir sem a invalidação faria a vaga ficar no ar.</p>
	 */
	private final Category jobs = new Category(DEFAULT_DYNAMIC_TTL, 500);

	/** Contador da landing: varre sessao, post e comentario; 10 min e irrelevante para o numero. */
	private final Category communityStats = new Category(Duration.ofMinutes(10), 4);

	/** Vagas externas: so mudam na importacao (boot/meia-noite). */
	private final Category externalJobs = new Category(Duration.ofMinutes(5), 16);

	/** Cartao de compartilhamento da pagina (PNG); muda so quando a pagina e editada. */
	private final Category pagePreviewCards = new Category(Duration.ofHours(1), 16);

	/** Busca de GIF do seletor: a chave inclui o termo, entao o teto de entradas e maior. */
	private final Category gifSearch = new Category(Duration.ofMinutes(10), 200);

	/** Repositorios e README publicos do GitHub, por login (importacao para o perfil). */
	private final Category githubRepositories = new Category(Duration.ofMinutes(3), 200);

	private final Category githubReadme = new Category(Duration.ofMinutes(3), 200);

	/**
	 * Miniatura de link: a leitura externa e a parte cara e o mesmo link aparece em varios posts.
	 * O teto e maior porque a chave inclui o endereco e o leitor.
	 */
	private final Category linkPreviews = new Category(Duration.ofMinutes(30), 2_000);

	/**
	 * Tallies of a rolling 24-hour window, read on every feed open by anyone: two minutes of delay
	 * do not change what the card means. One entry (the window has no parameters).
	 */
	private final Category trendingGames = new Category(Duration.ofMinutes(2), 4);

	/**
	 * Catalogo de figurinhas da comunidade e o indice do texto. O teto de publicacao e o de
	 * desativacao invalidam na hora (no pod que atende); o TTL cobre os outros pods.
	 */
	private final Category figurinhasComunidade = new Category(DEFAULT_DYNAMIC_TTL, 500);

	private final Category figurinhasComunidadeIndice = new Category(DEFAULT_DYNAMIC_TTL, 2_000);

	public Category getFigurinhasComunidade() {
		return figurinhasComunidade;
	}

	public Category getFigurinhasComunidadeIndice() {
		return figurinhasComunidadeIndice;
	}

	public Category getPublicProfiles() {
		return publicProfiles;
	}

	public Category getPublicRanking() {
		return publicRanking;
	}

	public Category getCommunities() {
		return communities;
	}

	public Category getEvents() {
		return events;
	}

	public Category getJobs() {
		return jobs;
	}

	public Category getCommunityStats() {
		return communityStats;
	}

	public Category getExternalJobs() {
		return externalJobs;
	}

	public Category getPagePreviewCards() {
		return pagePreviewCards;
	}

	public Category getGifSearch() {
		return gifSearch;
	}

	public Category getGithubRepositories() {
		return githubRepositories;
	}

	public Category getGithubReadme() {
		return githubReadme;
	}

	public Category getLinkPreviews() {
		return linkPreviews;
	}

	public Category getTrendingGames() {
		return trendingGames;
	}
}