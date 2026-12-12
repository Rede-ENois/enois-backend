package com.socialcoisa.rede.feed.domain;

import java.util.Map;

/**
 * Quanto texto cada TIPO de post aceita.
 *
 * O limite e por tipo porque o tipo e o formato da conversa: um divertido e um recado curto, um
 * tutorial e um texto de leitura. O teto de texto digitado e 10.000 — acima disso o formato deixa de
 * ser conversa e vira publicacao longa com outro lugar (o artigo, o blog, a pagina).
 *
 * - Artefato / formato longo (tutorial, artigo, a propria pagina): 10.000. E onde cabe passo a
 *   passo, codigo e log.
 * - Texto com peso (reclamacao, projeto, noticia, negocio, duvida): 5.000. Precisa de contexto,
 *   mas e conversa.
 * - Vitrine (oportunidade): 3.000. O anuncio e curto; o detalhe vai no arquivo ou no site.
 * - Tom (insight, revisao): 2.000. Um argumento ou uma avaliacao.
 * - Formato curto (divertido, momento, instante, enquete): 400/500. A leveza e o ponto.
 *
 * O padrao (tipo sem entrada propria) e 1.200. Todo numero e redondo e nenhum desceu do valor que
 * existia — quem ja escrevia cabia antes e continua cabendo.
 *
 * A regra e a mesma na criacao e na edicao (as duas leem daqui) e a tela mostra exatamente este
 * numero (`src/constants/post-content-limits.ts` no front espelha a tabela).
 */
public final class PostContentLimits {

	/** O teto de texto digitado de um post. A pagina em HTML nao conta aqui (tem teto proprio). */
	public static final int TETO = 10_000;

	private static final int PADRAO = 1_200;

	private static final Map<PostType, Integer> POR_TIPO = Map.ofEntries(
		Map.entry(PostType.DIVERTIDO, 400),
		Map.entry(PostType.MOMENT, 500),
		// Instante: efêmero de 1h — mesma leveza do Momento.
		Map.entry(PostType.INSTANTE, 500),
		// Enquete: o titulo da enquete (as alternativas têm limite proprio no PublishPostService).
		Map.entry(PostType.POLL, 400),
		// Tom: uma avaliacao focada; um argumento com nome proprio.
		Map.entry(PostType.REVIEW, 2_000),
		Map.entry(PostType.INSIGHT, 2_000),
		// Texto com peso: contexto de verdade.
		Map.entry(PostType.COMPLAINT, 5_000),
		Map.entry(PostType.PROJECT, 5_000),
		Map.entry(PostType.NEWS, 5_000),
		Map.entry(PostType.QUESTION, 5_000),
		// Conteúdo profissional: apresentação de serviço/projeto.
		Map.entry(PostType.BUSINESS, 5_000),
		// Vitrine: o anuncio aponta para o detalhe (arquivo, site).
		Map.entry(PostType.OPPORTUNITY, 3_000),
		// Artefato: passo a passo, codigo, log.
		Map.entry(PostType.TUTORIAL, 10_000),
		// O corpo do artigo (ate 10.000) fica na tabela `articles`; o `content` do post e o
		// titulo/resumo, com a mesma medida do artefato.
		Map.entry(PostType.ARTICLE, 10_000),
		// A pagina e um post do tipo PAGE: o texto (sem a pagina) acompanha o artefato; o HTML da
		// pagina tem teto proprio (SafeHtml.MAX_PAGE_HTML, 200.000).
		Map.entry(PostType.PAGE, 10_000));

	private PostContentLimits() {
	}

	public static int of(PostType type) {
		return type == null ? PADRAO : POR_TIPO.getOrDefault(type, PADRAO);
	}
}
