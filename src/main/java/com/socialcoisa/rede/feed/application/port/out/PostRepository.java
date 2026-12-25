package com.socialcoisa.rede.feed.application.port.out;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.socialcoisa.rede.feed.application.TrendingCursor;
import com.socialcoisa.rede.feed.domain.AuthorIdentity;
import com.socialcoisa.rede.feed.domain.Counters;
import com.socialcoisa.rede.feed.domain.Post;
import com.socialcoisa.rede.feed.domain.PostCounter;
import com.socialcoisa.rede.feed.domain.PostId;
import com.socialcoisa.rede.feed.domain.PostStatus;
import com.socialcoisa.rede.feed.domain.PostType;
import com.socialcoisa.rede.feed.domain.UserId;

public interface PostRepository {

	/**
	 * Saves the post's own fields. The counters are written only when the post is created: after that
	 * they belong to {@link #adjustCounter}, so saving a post loaded earlier never rolls them back.
	 */
	Post save(Post post);

	/**
	 * Locks the post row until the transaction ends and returns its current status (empty when it
	 * does not exist). Every write that also moves a counter takes this lock FIRST: inserting a
	 * reaction, comment, save, share or repost takes a shared lock on the post (foreign key), and two
	 * of those upgrading to the counter update deadlock each other. Locked first, they queue instead.
	 */
	Optional<PostStatus> lockForUpdate(PostId id);

	/** Adds {@code delta} to one counter in a single SQL update, never going below zero. */
	void adjustCounter(PostId id, PostCounter counter, int delta);

	/** The counters as stored now (read from the database, not from an already loaded post). */
	Counters counters(PostId id);

	Optional<Post> findById(PostId id);

	/** Efêmeros ativos (Momento, Instante) cujo prazo venceu (o worker de expiração). */
	List<Post> findExpiredEphemeral(Instant now, int limit);

	List<Post> findByIds(Collection<PostId> ids);

	/** TODOS os posts do autor, em qualquer status — uso da purga (sanitização por spam). */
	List<Post> findAllByAuthor(UserId authorId);

	/**
	 * Posts que anexam uma mídia, em qualquer status. É como a checagem de conteúdo explícito
	 * encontra tudo o que precisa sair do ar quando a imagem é barrada — a mesma imagem pode ter
	 * sido publicada mais de uma vez.
	 */
	List<Post> findByMediaId(String mediaId);

	/**
	 * Posts ativos criados desde um instante cujo texto publica algum link. É o que a varredura da
	 * barreira de links lê — sem este recorte, varrer tudo a cada rodada custaria o banco inteiro.
	 */
	List<Post> findActiveWithLinksSince(Instant since, int limit);

	/** "Para você"/Seguindo: o que as identidades sociais assinaram (BUSINESS nunca entra). */
	List<Post> findActiveByAuthors(Set<UserId> authorIds, Instant before, int limit);

	/** Perfil SOCIAL do autor: sem BLOG (ponteiro) e sem o que a identidade profissional assinou. */
	List<Post> findActiveByAuthor(UserId authorId, Instant before, int limit);

	/** Inteiro do que {@link #findActiveByAuthor} lista, sem paginação. */
	int countActiveByAuthor(UserId authorId);

	/** Republicação ativa desta pessoa para este post original (dedupe do botão). */
	Optional<Post> findActiveRepostByAuthorAndSource(UserId authorId, String sourcePostId);

	/**
	 * O texto da citação ativa desta pessoa para este post (o que ela republicou). É o que o dedupe
	 * do repost compara: o mesmo texto sobre o mesmo post já existe; outro texto é outra opinião.
	 */
	Optional<String> findActiveRepostContentByAuthorAndSource(UserId authorId, String sourcePostId);

	/** Quantas citações ativas desta pessoa existem para este post (dado antigo pode ter mais de uma). */
	long countActiveRepostsByAuthorAndSource(UserId authorId, String sourcePostId);

	/** Cópias ativas de um post (limpeza quando o original é apagado). */
	List<Post> findActiveRepostsBySource(String sourcePostId);

	List<Post> findActiveByCommunity(String communityId, Instant before, int limit);

	/** Posts de um canal privado — só o feed do canal chama (nunca os feeds gerais). */
	List<Post> findActiveByChannel(String channelId, Instant before, int limit);

	/** Feed "Tudo": exclui BLOG (conteúdo no blog) e BUSINESS (assina o feed corporativo). */
	List<Post> findActiveAll(Instant before, int limit);

	/**
	 * Posts que qualquer visitante, sem sessão, consegue abrir: ativos, PUBLIC, sem canal privado,
	 * sem efêmeros, BLOG nem BUSINESS. Do mais novo para o mais antigo — a fonte da listagem
	 * pública de posts (sitemap do site). Keyset: entram os estritamente anteriores a
	 * (createdAt, id) — no empate do instante, os de id menor.
	 */
	List<Post> findPubliclyReadable(Instant before, String afterId, int limit);

	List<Post> findActiveByType(PostType type, Instant before, int limit);

	/** Feed "Tudo" respeitando os assuntos bloqueados do leitor (posts sem tópico passam). */
	List<Post> findActiveAllExcludingTopics(Collection<String> blockedTopics, Instant before, int limit);

	List<Post> findActiveUnseen(UserId reader, Collection<String> blockedTopics, Instant before, int limit);

	List<Post> findActiveInteracted(UserId reader, Instant before, int limit);

	/** "Para você"/Seguindo respeitando os assuntos bloqueados do leitor. */
	List<Post> findActiveByAuthorsExcludingTopics(Set<UserId> authorIds, Collection<String> blockedTopics,
			Instant before, int limit);

	/** Em alta: mais reagidos nas últimas windowHours, ordenados por reações desc. */
	List<Post> findTrending(Instant since, Instant until, TrendingCursor after, int limit);

	/** Feed "Tudo" filtrado por tipos de post. */
	/** `resolved` (QUESTION): true = with an accepted answer, false = open, null = both. */
	List<Post> findActiveByTypes(Set<PostType> types, Boolean resolved, Instant before, int limit);

	/** Sets (or clears, with nulls) the accepted answer of a question; touches nothing else. */
	void updateAcceptedAnswer(PostId id, String commentId, Instant resolvedAt);

	/** Feed corporativo: só o que a identidade profissional assinou. */
	List<Post> findActiveCorporate(Instant before, int limit);

	/** Página do perfil profissional: só o que o dono assinou como CORPORATE. */
	List<Post> findActiveCorporateByAuthor(UserId authorId, Instant before, int limit);

}
