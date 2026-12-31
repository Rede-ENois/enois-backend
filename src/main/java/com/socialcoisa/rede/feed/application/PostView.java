package com.socialcoisa.rede.feed.application;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;

import com.socialcoisa.rede.feed.domain.AuthorIdentity;
import com.socialcoisa.rede.feed.domain.Counters;
import com.socialcoisa.rede.feed.domain.Post;
import com.socialcoisa.rede.feed.domain.PostType;
import com.socialcoisa.rede.feed.domain.ReactionType;
import com.socialcoisa.rede.feed.domain.Visibility;
import com.socialcoisa.rede.media.application.MediaSummaryView;
import com.socialcoisa.rede.profile.application.ContributorTagView;
import com.socialcoisa.rede.profile.application.NameStyleView;
import com.socialcoisa.rede.traducao.domain.LanguageDetector;

public record PostView(String id, String authorId, String authorUsername, String authorName, String authorAvatar,
		String authorBadge, List<String> authorBadges,
		PostType type, String content, String pageHtml, String articleBody, List<String> tags, List<String> mediaIds,
		Instant createdAt,
		Counters counters, ReactionType currentUserReaction, String communityId, CommunityView community,
		Instant editedAt,
		/** Prazo do Momento (null = post normal). O front mostra "some em Xh". */
		Instant expiresAt,
		/** Quem assinou: a apresentação (nome/@/avatar) acima vem da identidade dona do post. */
		AuthorIdentity authorIdentity,
		/** Moldura do avatar do autor (cosmético); nulo = sem moldura. */
		String authorAvatarFrame,
		/** Assunto do post (taxonomia da plataforma) ou null quando o autor não classificou. */
		String topic,
		/** Post original de uma republicação (null = post original). */
		String repostOf,
		/** @ do autor original, para o crédito no card. */
		String repostOfAuthor,
		/** Repost com opinião: o content é o comentário e o original aparece citado. */
		boolean repostWithOpinion,
		/** Conteúdo do original, preenchido na leitura dos reposts com opinião. */
		String repostOfContent,
		/** Mídias do original, preenchidas na leitura dos reposts com opinião. */
		List<String> repostOfMediaIds,
		/** Avatar do autor original (preenchido junto com a citação do repost com opinião). */
		String repostOfAvatar,
		/**
		 * Reaction counts per type ({"LIKE": 3}). Filled by the feed/post reads (one batched query
		 * per page) so the card does not fetch it per post; null where the read does not compute it
		 * (publish/edit responses).
		 */
		Map<ReactionType, Long> reactionSummary, boolean mediaSpoiler,
		/** Personalizacao do nome do autor (tema/fonte/cor); nulo = padrao. */
		NameStyleView authorStyle,
		/** Tag "Contribuinte" quando o autor tem selo ativo; nulo = nao e contribuinte. */
		ContributorTagView authorContributor,
		/** Notas de rodape aprovadas (verificacao da comunidade); vazio quando nao ha nenhuma. */
		List<PostNoteView> communityNotes,
		/** Nota do proprio leitor neste post, em qualquer estado; nulo quando ele nao enviou. */
		MyPostNoteView myNote,
		/** QUESTION only: the comment the asker accepted as the answer; null = none. */
		String acceptedCommentId,
		/**
		 * POLL only: alternativas, contagem e o voto de quem le; nulo nos demais tipos. Anexado em
		 * lote pelas leituras (uma consulta por pagina), nunca por um fetch do card.
		 */
		PollView poll,
		RepostedByView repostedBy,
		boolean currentUserReposted,
		/**
		 * The attachments of {@code mediaIds} that the reader may see, in the same order, with address,
		 * type and pixel size, so the card draws at its final height without fetching each one. Filled
		 * in one batch per page by the reads; {@code mediaIds} stays for older clients.
		 */
		List<MediaSummaryView> media,
		/**
		 * Selo "Humanidade Comprovada" do autor (true so com verificacao aprovada pelo provedor).
		 * Cosmetico: aparece ao lado do nome, como a moldura e a tag de contribuinte.
		 */
		boolean authorHumanityVerified,
		/** Título profissional do autor (headline do perfil); nulo quando não informado. */
		String authorHeadline,
		/** Selo "Apoiador" do autor: tem doação confirmada; falso = não é apoiador. */
		boolean authorApoiador,
		/**
		 * Tag "Aniversariante": a pessoa faz aniversário hoje (horário de Brasília). Sinal por
		 * página — quem lê depois não vê, como o efêmero vencido. Ver
		 * {@link com.socialcoisa.rede.shared.birthday.DiaDoNascimento}.
		 */
		boolean authorBirthdayToday,
		/**
		 * Fixado no topo do próprio perfil (#1139 do app): só a lista de posts do perfil marca; o
		 * card mostra o selo e o front o mantém no topo, fora da ordem cronológica.
		 */
		boolean pinned,
		/** Visibilidade da publicação; consumidores externos (cache/continuidade) só compartilham PUBLIC. */
		Visibility visibility) {

	/** The question has an accepted answer (derived, so it can never disagree with the id). */
	@JsonProperty
	public boolean resolved() {
		return acceptedCommentId != null;
	}

	/** Idioma predominante do conteúdo (pt-BR, en, es ou und), derivado na leitura. */
	@JsonProperty
	public String language() {
		return LanguageDetector.detect(content);
	}

	/** Comunidade onde o post foi publicado (nome para o texto "publicou em ...") + se quem le participa. */
	public record CommunityView(String id, String name, boolean joined) {
	}

	public record RepostedByView(String name, String username, String avatar, java.time.Instant at) {
	}

	public PostView withRepostedBy(RepostedByView by) {
		return new PostView(id, authorId, authorUsername, authorName, authorAvatar,
			authorBadge, authorBadges, type, content, pageHtml, articleBody, tags, mediaIds, createdAt,
			counters, currentUserReaction, communityId, community, editedAt, expiresAt,
			authorIdentity, authorAvatarFrame, topic, repostOf, repostOfAuthor, repostWithOpinion,
			repostOfContent, repostOfMediaIds, repostOfAvatar, reactionSummary, mediaSpoiler, authorStyle,
			authorContributor, communityNotes, myNote, acceptedCommentId, poll, by, currentUserReposted, media, authorHumanityVerified, authorHeadline, authorApoiador, authorBirthdayToday, pinned, visibility);
	}

	/**
	 * Post sem o corpo da pagina: e o formato de listagem, de feed e das respostas de publicacao e
	 * edicao. A pagina de um post do tipo PAGE pode ser grande (dezenas de milhares de caracteres)
	 * e nao tem por que viajar em toda listagem — quem precisa dela pede o post unico, que anexa o
	 * HTML via {@link #withPageHtml(String)}.
	 *
	 * Ha um motivo concreto alem do tamanho: a camada de idempotencia guarda o corpo da resposta
	 * das escritas, e um HTML grande nao cabe nesse registro (a escrita chega a falhar depois de o
	 * post ja ter sido gravado). Devolver so o essencial mantem essas respostas pequenas.
	 */
	public static PostView from(Post post) {
		return new PostView(post.id().value(), post.authorId().value(), null, null, null, null, List.of(),
			post.type(), post.content(), null, null, post.tags(), post.mediaIds(), post.createdAt(), post.counters(),
			null, post.communityId(), null, post.editedAt(), post.expiresAt(), post.authorIdentity(), null,
			post.topic(), post.repostOf(), post.repostOfAuthor(), post.repostWithOpinion(), null, List.of(), null,
			null, post.mediaSpoiler(), null, null, List.of(), null, post.acceptedCommentId(), null, null, false, List.of(), false, null, false, false, false, post.visibility());
	}

	public static PostView from(Post post, String authorUsername, String authorName, String authorAvatar) {
		return from(post, authorUsername, authorName, authorAvatar, List.of());
	}

	/**
	 * Com TODOS os emblemas do autor (até 5 PNGs junto ao nome, onde ele aparecer): o perfil mostra
	 * a lista inteira, e o resto do app passa a mostrar a mesma coisa.
	 *
	 * `authorBadge` continua sendo o primeiro — é o campo que uma versão antiga do app lê.
	 */
	public static PostView from(Post post, String authorUsername, String authorName, String authorAvatar,
			List<String> authorBadges) {
		return from(post, authorUsername, authorName, authorAvatar, authorBadges, post.authorIdentity());
	}

	/** A apresentação vem da identidade que assinou (social ou profissional). */
	public static PostView from(Post post, String authorUsername, String authorName, String authorAvatar,
			List<String> authorBadges, AuthorIdentity authorIdentity) {
		List<String> badges = authorBadges == null ? List.of() : List.copyOf(authorBadges);
		return new PostView(post.id().value(), post.authorId().value(), authorUsername, authorName, authorAvatar,
			badges.isEmpty() ? null : badges.get(0), badges, post.type(), post.content(), null, null, post.tags(),
			post.mediaIds(), post.createdAt(), post.counters(), null, post.communityId(), null, post.editedAt(),
			post.expiresAt(), authorIdentity, null, post.topic(), post.repostOf(), post.repostOfAuthor(),
			post.repostWithOpinion(), null, List.of(), null, null, post.mediaSpoiler(), null, null, List.of(), null,
			post.acceptedCommentId(), null, null, false, List.of(), false, null, false, false, false, post.visibility());
	}

	/** Anexa a moldura do avatar do autor (cosmético) depois do enriquecimento do perfil. */
	public PostView withAvatarFrame(String frame) {
		return new PostView(id, authorId, authorUsername, authorName, authorAvatar, authorBadge, authorBadges, type,
			content, pageHtml, articleBody, tags, mediaIds, createdAt, counters, currentUserReaction, communityId,
			community, editedAt, expiresAt, authorIdentity, frame, topic, repostOf, repostOfAuthor, repostWithOpinion, repostOfContent, repostOfMediaIds, repostOfAvatar,
			reactionSummary, mediaSpoiler, authorStyle, authorContributor, communityNotes, myNote, acceptedCommentId, poll, repostedBy, currentUserReposted, media, authorHumanityVerified, authorHeadline, authorApoiador,
			authorBirthdayToday, pinned, visibility);
	}

	public PostView withCurrentUserReaction(ReactionType reaction) {
		return new PostView(id, authorId, authorUsername, authorName, authorAvatar, authorBadge, authorBadges, type,
			content, pageHtml, articleBody, tags, mediaIds, createdAt, counters, reaction, communityId, community,
			editedAt, expiresAt, authorIdentity, authorAvatarFrame, topic, repostOf, repostOfAuthor, repostWithOpinion, repostOfContent, repostOfMediaIds, repostOfAvatar,
			reactionSummary, mediaSpoiler, authorStyle, authorContributor, communityNotes, myNote, acceptedCommentId, poll, repostedBy, currentUserReposted, media, authorHumanityVerified, authorHeadline, authorApoiador,
			authorBirthdayToday, pinned, visibility);
	}

	/** Anexa o HTML da pagina; so o post unico faz isso (ver {@link #from(Post)}). */
	public PostView withPageHtml(String pageHtml) {
		return new PostView(id, authorId, authorUsername, authorName, authorAvatar, authorBadge, authorBadges, type,
			content, pageHtml, articleBody, tags, mediaIds, createdAt, counters, currentUserReaction, communityId,
			community, editedAt, expiresAt, authorIdentity, authorAvatarFrame, topic, repostOf, repostOfAuthor, repostWithOpinion, repostOfContent, repostOfMediaIds, repostOfAvatar,
			reactionSummary, mediaSpoiler, authorStyle, authorContributor, communityNotes, myNote, acceptedCommentId, poll, repostedBy, currentUserReposted, media, authorHumanityVerified, authorHeadline, authorApoiador,
			authorBirthdayToday, pinned, visibility);
	}

	/** Anexa a comunidade (nome + participacao do leitor) depois do enriquecimento. */
	public PostView withCommunity(String communityId, CommunityView community) {
		return new PostView(id, authorId, authorUsername, authorName, authorAvatar, authorBadge, authorBadges, type,
			content, pageHtml, articleBody, tags, mediaIds, createdAt, counters, currentUserReaction, communityId,
			community, editedAt, expiresAt, authorIdentity, authorAvatarFrame, topic, repostOf, repostOfAuthor, repostWithOpinion, repostOfContent, repostOfMediaIds, repostOfAvatar,
			reactionSummary, mediaSpoiler, authorStyle, authorContributor, communityNotes, myNote, acceptedCommentId, poll, repostedBy, currentUserReposted, media, authorHumanityVerified, authorHeadline, authorApoiador,
			authorBirthdayToday, pinned, visibility);
	}

	/** Anexa a citação do original (só reposts com opinião precisam; a listagem busca em lote). */
	public PostView withRepostQuote(String originalContent, List<String> originalMediaIds, String originalAvatar) {
		return new PostView(id, authorId, authorUsername, authorName, authorAvatar, authorBadge, authorBadges, type,
			content, pageHtml, articleBody, tags, mediaIds, createdAt, counters, currentUserReaction, communityId,
			community, editedAt, expiresAt, authorIdentity, authorAvatarFrame, topic, repostOf, repostOfAuthor,
			repostWithOpinion, originalContent, originalMediaIds == null ? List.of() : originalMediaIds, originalAvatar,
			reactionSummary, mediaSpoiler, authorStyle, authorContributor, communityNotes, myNote, acceptedCommentId, poll, repostedBy, currentUserReposted, media, authorHumanityVerified, authorHeadline, authorApoiador,
			authorBirthdayToday, pinned, visibility);
	}

	public PostView withReactionSummary(Map<ReactionType, Long> summary) {
		return new PostView(id, authorId, authorUsername, authorName, authorAvatar, authorBadge, authorBadges, type,
			content, pageHtml, articleBody, tags, mediaIds, createdAt, counters, currentUserReaction, communityId,
			community, editedAt, expiresAt, authorIdentity, authorAvatarFrame, topic, repostOf, repostOfAuthor,
			repostWithOpinion, repostOfContent, repostOfMediaIds, repostOfAvatar, summary, mediaSpoiler, authorStyle, authorContributor, communityNotes, myNote, acceptedCommentId, poll, repostedBy, currentUserReposted, media, authorHumanityVerified, authorHeadline, authorApoiador,
			authorBirthdayToday, pinned, visibility);
	}

	/** Anexa o corpo do artigo; so a leitura do post unico faz isso (mesma regra da pagina). */
	/** Anexa a personalizacao do nome do autor (cosmetico) depois do enriquecimento do perfil. */
	public PostView withAuthorStyle(NameStyleView style) {
		return new PostView(id, authorId, authorUsername, authorName, authorAvatar, authorBadge, authorBadges, type,
			content, pageHtml, articleBody, tags, mediaIds, createdAt, counters, currentUserReaction, communityId,
			community, editedAt, expiresAt, authorIdentity, authorAvatarFrame, topic, repostOf, repostOfAuthor,
			repostWithOpinion, repostOfContent, repostOfMediaIds, repostOfAvatar, reactionSummary, mediaSpoiler, style,
			authorContributor, communityNotes, myNote, acceptedCommentId, poll, repostedBy, currentUserReposted, media, authorHumanityVerified, authorHeadline, authorApoiador,
			authorBirthdayToday, pinned, visibility);
	}

	/** Anexa a tag de contribuinte do autor (cosmetica) depois de conferir os selos ativos. */
	public PostView withContributor(ContributorTagView tag) {
		return new PostView(id, authorId, authorUsername, authorName, authorAvatar, authorBadge, authorBadges, type,
			content, pageHtml, articleBody, tags, mediaIds, createdAt, counters, currentUserReaction, communityId,
			community, editedAt, expiresAt, authorIdentity, authorAvatarFrame, topic, repostOf, repostOfAuthor,
			repostWithOpinion, repostOfContent, repostOfMediaIds, repostOfAvatar, reactionSummary, mediaSpoiler, authorStyle, tag,
			communityNotes, myNote, acceptedCommentId, poll, repostedBy, currentUserReposted, media, authorHumanityVerified, authorHeadline, authorApoiador,
			authorBirthdayToday, pinned, visibility);
	}

	/** Anexa o selo "Humanidade Comprovada" do autor (cosmetico; lote por pagina). */
	public PostView withAuthorHumanityVerified(boolean verified) {
		return new PostView(id, authorId, authorUsername, authorName, authorAvatar, authorBadge, authorBadges, type,
			content, pageHtml, articleBody, tags, mediaIds, createdAt, counters, currentUserReaction, communityId,
			community, editedAt, expiresAt, authorIdentity, authorAvatarFrame, topic, repostOf, repostOfAuthor,
			repostWithOpinion, repostOfContent, repostOfMediaIds, repostOfAvatar, reactionSummary, mediaSpoiler, authorStyle,
			authorContributor, communityNotes, myNote, acceptedCommentId, poll, repostedBy, currentUserReposted, media,
			verified, authorHeadline, false, authorBirthdayToday, pinned, visibility);
	}

	/** Anexa o selo "Apoiador" do autor (cosmetico; lote por pagina, como o de humanidade). */
	public PostView withAuthorApoiador(boolean apoiador) {
		return new PostView(id, authorId, authorUsername, authorName, authorAvatar, authorBadge, authorBadges, type,
			content, pageHtml, articleBody, tags, mediaIds, createdAt, counters, currentUserReaction, communityId,
			community, editedAt, expiresAt, authorIdentity, authorAvatarFrame, topic, repostOf, repostOfAuthor,
			repostWithOpinion, repostOfContent, repostOfMediaIds, repostOfAvatar, reactionSummary, mediaSpoiler, authorStyle,
			authorContributor, communityNotes, myNote, acceptedCommentId, poll, repostedBy, currentUserReposted, media,
			authorHumanityVerified, authorHeadline, apoiador, authorBirthdayToday, pinned, visibility);
	}

	/** Anexa o titulo profissional do autor (headline do perfil; lote por pagina). */
	public PostView withAuthorHeadline(String headline) {
		return new PostView(id, authorId, authorUsername, authorName, authorAvatar, authorBadge, authorBadges, type,
			content, pageHtml, articleBody, tags, mediaIds, createdAt, counters, currentUserReaction, communityId,
			community, editedAt, expiresAt, authorIdentity, authorAvatarFrame, topic, repostOf, repostOfAuthor,
			repostWithOpinion, repostOfContent, repostOfMediaIds, repostOfAvatar, reactionSummary, mediaSpoiler, authorStyle,
			authorContributor, communityNotes, myNote, acceptedCommentId, poll, repostedBy, currentUserReposted, media,
			authorHumanityVerified, headline, authorApoiador, authorBirthdayToday, pinned, visibility);
	}

	/** Anexa as notas de rodape aprovadas e a nota do leitor (cosmetico; lote por pagina). */
	public PostView withNotes(List<PostNoteView> notes, MyPostNoteView mine) {
		return new PostView(id, authorId, authorUsername, authorName, authorAvatar, authorBadge, authorBadges, type,
			content, pageHtml, articleBody, tags, mediaIds, createdAt, counters, currentUserReaction, communityId,
			community, editedAt, expiresAt, authorIdentity, authorAvatarFrame, topic, repostOf, repostOfAuthor,
			repostWithOpinion, repostOfContent, repostOfMediaIds, repostOfAvatar, reactionSummary, mediaSpoiler, authorStyle,
			authorContributor, notes == null ? List.of() : List.copyOf(notes), mine, acceptedCommentId, poll, repostedBy, currentUserReposted, media, authorHumanityVerified, authorHeadline, authorApoiador,
			authorBirthdayToday, pinned, visibility);
	}

	/** Anexa o estado da enquete (lote por pagina nas leituras; resposta direta no voto). */
	public PostView withPoll(PollView poll) {
		return new PostView(id, authorId, authorUsername, authorName, authorAvatar, authorBadge, authorBadges, type,
			content, pageHtml, articleBody, tags, mediaIds, createdAt, counters, currentUserReaction, communityId,
			community, editedAt, expiresAt, authorIdentity, authorAvatarFrame, topic, repostOf, repostOfAuthor,
			repostWithOpinion, repostOfContent, repostOfMediaIds, repostOfAvatar, reactionSummary, mediaSpoiler, authorStyle,
			authorContributor, communityNotes, myNote, acceptedCommentId, poll, repostedBy, currentUserReposted, media, authorHumanityVerified, authorHeadline, authorApoiador,
			authorBirthdayToday, pinned, visibility);
	}

	/** Marca se o leitor corrente já republicou este post (batch no enrich). */
	public PostView withCurrentUserReposted(boolean value) {
		return new PostView(id, authorId, authorUsername, authorName, authorAvatar, authorBadge, authorBadges, type,
			content, pageHtml, articleBody, tags, mediaIds, createdAt, counters, currentUserReaction, communityId, community,
			editedAt, expiresAt, authorIdentity, authorAvatarFrame, topic, repostOf, repostOfAuthor, repostWithOpinion, repostOfContent, repostOfMediaIds, repostOfAvatar,
			reactionSummary, mediaSpoiler, authorStyle, authorContributor, communityNotes, myNote, acceptedCommentId, poll, repostedBy, value, media, authorHumanityVerified, authorHeadline, authorApoiador, authorBirthdayToday, pinned, visibility);
	}

	/** Resolves {@code mediaIds} against a page-wide lookup (see GetMediaSummariesUseCase). */
	public PostView withMedia(Map<String, MediaSummaryView> byId) {
		return new PostView(id, authorId, authorUsername, authorName, authorAvatar, authorBadge, authorBadges, type,
			content, pageHtml, articleBody, tags, mediaIds, createdAt, counters, currentUserReaction, communityId,
			community, editedAt, expiresAt, authorIdentity, authorAvatarFrame, topic, repostOf, repostOfAuthor,
			repostWithOpinion, repostOfContent, repostOfMediaIds, repostOfAvatar, reactionSummary, mediaSpoiler, authorStyle,
			authorContributor, communityNotes, myNote, acceptedCommentId, poll, repostedBy, currentUserReposted,
			MediaSummaryView.inOrder(mediaIds, byId), authorHumanityVerified, authorHeadline, authorApoiador, authorBirthdayToday, pinned, visibility);
	}

	public PostView withArticleBody(String body) {
		return new PostView(id, authorId, authorUsername, authorName, authorAvatar, authorBadge, authorBadges, type,
			content, pageHtml, body, tags, mediaIds, createdAt, counters, currentUserReaction, communityId, community,
			editedAt, expiresAt, authorIdentity, authorAvatarFrame, topic, repostOf, repostOfAuthor, repostWithOpinion, repostOfContent, repostOfMediaIds, repostOfAvatar,
			reactionSummary, mediaSpoiler, authorStyle, authorContributor, communityNotes, myNote, acceptedCommentId, poll, repostedBy, currentUserReposted, media, authorHumanityVerified, authorHeadline, authorApoiador,
			authorBirthdayToday, pinned, visibility);
	}

	/** Anexa a tag "Aniversariante" do autor (cosmetico; lote por pagina). */
	public PostView withAuthorBirthdayToday(boolean birthdayToday) {
		return new PostView(id, authorId, authorUsername, authorName, authorAvatar, authorBadge, authorBadges, type,
			content, pageHtml, articleBody, tags, mediaIds, createdAt, counters, currentUserReaction, communityId,
			community, editedAt, expiresAt, authorIdentity, authorAvatarFrame, topic, repostOf, repostOfAuthor,
			repostWithOpinion, repostOfContent, repostOfMediaIds, repostOfAvatar, reactionSummary, mediaSpoiler, authorStyle,
			authorContributor, communityNotes, myNote, acceptedCommentId, poll, repostedBy, currentUserReposted, media,
			authorHumanityVerified, authorHeadline, authorApoiador, birthdayToday, pinned, visibility);
	}

	/** Marca o post como o fixado no topo do perfil; só a leitura de `GET /users/{username}/posts` faz isso. */
	public PostView withPinned(boolean value) {
		return new PostView(id, authorId, authorUsername, authorName, authorAvatar, authorBadge, authorBadges, type,
			content, pageHtml, articleBody, tags, mediaIds, createdAt, counters, currentUserReaction, communityId,
			community, editedAt, expiresAt, authorIdentity, authorAvatarFrame, topic, repostOf, repostOfAuthor,
			repostWithOpinion, repostOfContent, repostOfMediaIds, repostOfAvatar, reactionSummary, mediaSpoiler, authorStyle,
			authorContributor, communityNotes, myNote, acceptedCommentId, poll, repostedBy, currentUserReposted, media,
			authorHumanityVerified, authorHeadline, authorApoiador, authorBirthdayToday, value, visibility);
	}
}
