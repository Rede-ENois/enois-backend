package com.socialcoisa.rede.feed.application;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.socialcoisa.rede.contributions.application.port.out.UserSealRepository;
import com.socialcoisa.rede.corporate.domain.CorporateProfile;
import com.socialcoisa.rede.feed.application.port.out.PollRepository;
import com.socialcoisa.rede.feed.application.port.out.PostRepository;
import com.socialcoisa.rede.feed.application.port.out.PostCommunityReader;
import com.socialcoisa.rede.feed.application.port.out.PostInteractionRepository;
import com.socialcoisa.rede.feed.application.port.out.PostRepostRepository;
import com.socialcoisa.rede.feed.domain.AuthorIdentity;
import com.socialcoisa.rede.feed.domain.Post;
import com.socialcoisa.rede.feed.domain.PostId;
import com.socialcoisa.rede.feed.domain.ReactionType;
import com.socialcoisa.rede.feed.domain.UserId;
import com.socialcoisa.rede.identity.application.port.out.IdentityVerificationRepository;
import com.socialcoisa.rede.media.application.port.in.GetMediaSummariesUseCase;
import com.socialcoisa.rede.profile.application.ContributorTagView;
import com.socialcoisa.rede.profile.application.NameStyleView;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;
import com.socialcoisa.rede.profile.domain.UserProfile;
import com.socialcoisa.rede.shared.birthday.DiaDoNascimento;
import com.socialcoisa.rede.shared.blocks.BlockedUsersReader;
import com.socialcoisa.rede.shared.sanctions.SanctionGateReader;
import com.socialcoisa.rede.shared.web.CursorCodec;

/**
 * Monta a página do feed: o enriquecimento dos posts e o cursor da próxima página.
 *
 * <p>Sai do {@link GetFeedService} porque é o mesmo trabalho para <b>todo</b> tipo de feed — social,
 * comunidade, canal, corporativo, perfil, salvos, "Para você". O serviço decide quais posts entram;
 * aqui eles viram {@link PostView} e o cursor sai da <b>janela lida do banco</b>, não da lista
 * exibida: com um post escondido por bloqueio a página fica menor, e um cursor tirado da lista
 * exibida faria o scroll infinito achar que chegou ao fim.</p>
 */
@Component
public class FeedPageAssembler {

	private final PostInteractionRepository postInteractionRepository;
	private final UserProfileRepository userProfileRepository;
	private final UserSealRepository userSeals;
	private final BlockedUsersReader blockedUsersReader;
	private final PostCommunityReader postCommunityReader;
	private final PostNoteService postNotes;
	private final PollRepository polls;
	private final PostRepostRepository postReposts;
	private final GetMediaSummariesUseCase mediaSummaries;
	private final SanctionGateReader sanctionGate;
	private final IdentityVerificationRepository identityVerifications;
	private final com.socialcoisa.rede.doacoes.application.port.out.DoacaoRepository doacoes;
	private final com.socialcoisa.rede.corporate.application.port.out.CorporateProfileRepository corporateProfiles;
	private final CursorCodec cursorCodec;
	private final Clock clock;
	private final DiaDoNascimento aniversarios;

	private final com.socialcoisa.rede.feed.application.port.out.PostRepository postRepository;

	public FeedPageAssembler(PostInteractionRepository postInteractionRepository, PostRepository postRepository,
			UserProfileRepository userProfileRepository, UserSealRepository userSeals,
			BlockedUsersReader blockedUsersReader, PostCommunityReader postCommunityReader,
			PostNoteService postNotes, PollRepository polls, PostRepostRepository postReposts,
			GetMediaSummariesUseCase mediaSummaries, SanctionGateReader sanctionGate,
			IdentityVerificationRepository identityVerifications,
			com.socialcoisa.rede.doacoes.application.port.out.DoacaoRepository doacoes,
			com.socialcoisa.rede.corporate.application.port.out.CorporateProfileRepository corporateProfiles,
			CursorCodec cursorCodec, Clock clock) {
		this.postRepository = postRepository;
		this.postInteractionRepository = postInteractionRepository;
		this.userProfileRepository = userProfileRepository;
		this.userSeals = userSeals;
		this.blockedUsersReader = blockedUsersReader;
		this.postCommunityReader = postCommunityReader;
		this.postNotes = postNotes;
		this.polls = polls;
		this.postReposts = postReposts;
		this.mediaSummaries = mediaSummaries;
		this.sanctionGate = sanctionGate;
		this.identityVerifications = identityVerifications;
		this.doacoes = doacoes;
		this.corporateProfiles = corporateProfiles;
		this.cursorCodec = cursorCodec;
		this.clock = clock;
		this.aniversarios = new DiaDoNascimento(userProfileRepository, clock);
	}

	/** A página com o cursor tirado da janela lida do banco. */
	FeedPage da(List<Post> exibidos, List<Post> janela, int limit, UserId viewer) {
		return new FeedPage(enrich(exibidos, viewer), nextCursor(janela, limit));
	}

	/** A página com um cursor próprio — os caminhos com cursor composto ("Para você"), calculam fora. */
	FeedPage comCursor(List<PostView> views, String nextCursor) {
		return new FeedPage(views, nextCursor);
	}

	/** Cursor da janela: a página está cheia quando o banco devolveu `limit` posts. */
	String nextCursor(List<Post> janela, int limit) {
		return janela.size() == limit
			? cursorCodec.encode(janela.get(janela.size() - 1).createdAt())
			: null;
	}

	/** O enriquecimento da página lê bloqueio/mute por conta própria. */
	List<PostView> enrich(List<Post> posts, UserId currentUserId) {
		return enrich(posts, currentUserId, null);
	}

	/**
	 * Versão com o conjunto de bloqueios já em mão: o "Para você" busca o conjunto uma vez e o
	 * reusa no enrich da página e no enrich dos reposts mesclados — sem repetir as consultas de
	 * bloqueio/mute a cada chamada. Null busca por conta própria (todos os outros caminhos).
	 */
	List<PostView> enrich(List<Post> posts, UserId currentUserId, Set<String> knownHidden) {
		if (posts.isEmpty()) {
			return List.of();
		}
		// Efêmero vencido sai da listagem mesmo antes do worker passar (janela de até 5 min).
		java.time.Instant now = clock.instant();
		List<Post> unexpired = posts.stream().filter(post -> !post.expired(now)).toList();
		if (unexpired.isEmpty()) {
			return List.of();
		}
		Set<String> hidden = knownHidden != null ? knownHidden
			: blockedUsersReader.hiddenIdsFor(currentUserId != null ? currentUserId.value() : null);
		List<Post> visible = hidden.isEmpty() ? unexpired
			: unexpired.stream().filter(post -> !hidden.contains(post.authorId().value())).toList();
		if (visible.isEmpty()) {
			return List.of();
		}
		Set<String> authorIds = visible.stream()
			.map(p -> p.authorId().value())
			.collect(Collectors.toSet());
		Map<String, UserProfile> profiles = userProfileRepository.findAllByIds(authorIds).stream()
			.collect(Collectors.toMap(UserProfile::id, Function.identity()));
		// Banido vira "Usuário" (issue #1021): o post/comentário continua — sumir deixava o fio
		// desconexo — mas sem nome, @, avatar nem badges, que é a anonimização que o perfil já
		// aplica. Em lote, uma consulta por página.
		Set<String> bannedAuthors = sanctionGate.bannedAmong(profiles.keySet());
		// Quem tem selo ativo ganha a tag "Contribuinte" junto do nome, em lote.
		Set<String> contributorIds = userSeals.findActiveUserIds(profiles.keySet());
		// Selo "Humanidade Comprovada": também em lote (uma consulta por página).
		Set<String> humanityVerified = identityVerifications.verifiedAmong(profiles.keySet());
		Set<String> apoiadores = doacoes.confirmedUserIds(profiles.keySet());
		Set<String> aniversariantes = aniversarios.aniversariantes(profiles.keySet());
		// A apresentação de quem assinou: post CORPORATE mostra o perfil profissional (nome, @,
		// avatar), nunca a identidade pessoal. Uma consulta em lote para a página inteira.
		Set<String> corporateAuthorIds = visible.stream()
			.filter(p -> p.authorIdentity() == AuthorIdentity.CORPORATE)
			.map(p -> p.authorId().value())
			.collect(Collectors.toSet());
		Map<String, CorporateProfile> corporate = corporateAuthorIds
			.isEmpty() ? Map.of()
			: corporateProfiles.findByUserIds(corporateAuthorIds).stream()
				.collect(Collectors.toMap(CorporateProfile::userId,
					Function.identity()));
		// Comunidade dos posts da pagina: nome para o "publicou em ..." e se o leitor ja participa
		// (a consulta e em lote, uma para a pagina inteira).
		java.util.Set<String> communityIds = visible.stream()
			.map(Post::communityId)
			.filter(java.util.Objects::nonNull)
			.collect(Collectors.toSet());
		Map<String, PostCommunityReader.CommunityRef> communities = postCommunityReader
			.byIds(communityIds, currentUserId == null ? null : currentUserId.value());

		List<PostId> postIds = visible.stream().map(Post::id).toList();
		List<String> postIdValues = postIds.stream().map(PostId::value).toList();
		Map<String, List<PostNoteView>> notesByPost = postNotes.viewsByPost(postIdValues, hidden);
		Map<String, MyPostNoteView> myNotes = currentUserId == null ? Map.of()
			: postNotes.mineByPost(currentUserId.value(), postIdValues);
		// Sem sessao (link compartilhado aberto por quem recebeu) nao ha reacao do visitante para
		// buscar: a leitura publica nao pode depender de um usuario logado.
		Map<PostId, ReactionType> currentUserReactions = currentUserId == null ? Map.of()
			: postInteractionRepository.findReactionsByUserAndPostIds(currentUserId, postIds);
		// Reaction pills for the whole page in one query: the card used to fetch them per post.
		Map<PostId, Map<ReactionType, Long>> reactionSummaries = postInteractionRepository
			.countReactionsByPostIds(postIds, hidden);
		// Enquete: alternativas, contagem e o voto de quem le, em lote para a página inteira.
		Map<String, List<String>> pollOptions = polls.optionsByPostIds(postIdValues);
		Map<String, Map<Integer, Long>> pollCounts = pollOptions.isEmpty() ? Map.of()
			: polls.countsByPostIds(pollOptions.keySet());
		Map<String, List<Integer>> myVotes = currentUserId == null || pollOptions.isEmpty() ? Map.of()
			: polls.myVotesByPostIds(currentUserId, pollOptions.keySet());
		// Configuracao (multipla escolha e prazo); enquete antiga sem linha le como SIMPLES.
		Map<String, com.socialcoisa.rede.feed.domain.PollConfig> pollConfigs = pollOptions.isEmpty() ? Map.of()
			: polls.configsByPostIds(pollOptions.keySet());
		Map<String, Long> pollVoters = pollOptions.isEmpty() ? Map.of() : polls.votersCountByPostIds(pollOptions.keySet());
		// Reposts puros do viewer: batch check para marcar currentUserReposted.
		Set<String> repostedByViewer = currentUserId == null ? Set.of()
			: postReposts.findPostIdsRepostedByUser(currentUserId.value(), postIdValues);
		// Citação do repost com opinião: busca em UMA consulta o post que cada pessoa repostou. É ele
		// que o card cita — citar o original raiz sumia com a opinião de quem foi repostado.
		java.util.Set<String> quotedIds = visible.stream()
			.filter(p -> p.repostWithOpinion() && p.repostOf() != null)
			.map(Post::repostOf)
			.collect(Collectors.toSet());
		Map<String, Post> quotedPosts = quotedIds.isEmpty() ? Map.of()
			: quotedPostsDoCatalogo(quotedIds);
		// Autores dos posts citados: busca em lote pra exibir o avatar no crédito do repost.
		// Variável final porque o lambda do stream abaixo referencia ela.
		java.util.Set<String> quotedAuthorIds = quotedPosts.values().stream()
			.map(p -> p.authorId().value())
			.filter(id -> !profiles.containsKey(id))
			.collect(Collectors.toSet());
		final Map<String, UserProfile> allProfiles;
		if (quotedAuthorIds.isEmpty()) {
			allProfiles = profiles;
		} else {
			allProfiles = new java.util.HashMap<>(profiles);
			userProfileRepository.findAllByIds(quotedAuthorIds)
				.forEach(p -> allProfiles.put(p.id(), p));
		}
		// Attachments of the whole page (address, type, pixel size) in ONE query, so the card draws
		// at its final height instead of fetching each media and growing after it loads.
		Map<String, com.socialcoisa.rede.media.application.MediaSummaryView> mediaById = mediaSummaries
			.visibleByIds(visible.stream().flatMap(p -> p.mediaIds().stream()).collect(Collectors.toSet()));
		return visible.stream()
			.map(post -> {
				UserProfile profile = allProfiles.get(post.authorId().value());
				var corporateProfile = corporate.get(post.authorId().value());
				// Conta banida (com perfil ainda no banco) ou com perfil removido: o conteúdo fica,
				// a identidade não — o nome cai para o rótulo genérico, nunca para o id cru (#1021).
				boolean banned = bannedAuthors.contains(post.authorId().value());
				boolean autorSemPerfil = corporateProfile == null && profile == null;
				PostView view = PostView.from(post,
					banned ? null
						: corporateProfile != null ? corporateProfile.username()
							: profile != null ? profile.username() : null,
					banned || autorSemPerfil ? GetFeedService.BANNED_DISPLAY_NAME
						: corporateProfile != null ? corporateProfile.name()
							: profile.displayWithNickname(),
					banned ? null
						: corporateProfile != null ? corporateProfile.avatar()
							: profile != null ? profile.avatar() : null,
					banned ? List.of() : profile != null ? profile.allBadges() : List.of())
					.withAvatarFrame(banned ? null : profile != null ? profile.avatarFrame() : null)
					.withAuthorStyle(corporateProfile == null ? NameStyleView.from(profile) : null)
					.withContributor(corporateProfile == null && contributorIds.contains(post.authorId().value())
						? ContributorTagView.from(profile) : null)
					.withAuthorHumanityVerified(corporateProfile == null
						&& humanityVerified.contains(post.authorId().value()))
					.withAuthorApoiador(corporateProfile == null && apoiadores.contains(post.authorId().value()))
					.withAuthorBirthdayToday(corporateProfile == null
						&& aniversariantes.contains(post.authorId().value()))
					.withAuthorHeadline(corporateProfile != null ? corporateProfile.headline()
						: profile != null ? profile.headline() : null);
				ReactionType reaction = currentUserReactions.get(post.id());
				PostView withReaction = (reaction != null ? view.withCurrentUserReaction(reaction) : view)
					.withReactionSummary(reactionSummaries.getOrDefault(post.id(), Map.of()));
				if (post.repostWithOpinion() && post.repostOf() != null) {
					Post quoted = quotedPosts.get(post.repostOf());
					if (quoted != null) {
						UserProfile quotedAuthor = allProfiles.get(quoted.authorId().value());
						withReaction = withReaction.withRepostQuote(quoted.content(), quoted.mediaIds(),
							quotedAuthor != null ? quotedAuthor.avatar() : null);
					}
				}
				PostCommunityReader.CommunityRef community = post.communityId() == null ? null
					: communities.get(post.communityId());
				PostView withCommunity = community == null ? withReaction
					: withReaction.withCommunity(community.id(),
						new PostView.CommunityView(community.id(), community.name(), community.joined()));
				PostView withNotesView = withCommunity.withNotes(
					notesByPost.getOrDefault(post.id().value(), List.of()), myNotes.get(post.id().value()));
				boolean userReposted = repostedByViewer.contains(post.id().value());
				PostView withRepostedFlag = userReposted ? withNotesView.withCurrentUserReposted(true) : withNotesView;
				List<String> options = pollOptions.get(post.id().value());
				if (options == null) {
					return withRepostedFlag;
				}
				Map<Integer, Long> counts = pollCounts.getOrDefault(post.id().value(), Map.of());
				List<Long> perOption = new ArrayList<>(options.size());
				for (int position = 0; position < options.size(); position++) {
					perOption.add(counts.getOrDefault(position, 0L));
				}
				// Na multipla escolha a pessoa pode marcar varias: o total conta PESSOAS, nao votos.
				long total = pollVoters.getOrDefault(post.id().value(), 0L);
				var config = pollConfigs.getOrDefault(post.id().value(),
					com.socialcoisa.rede.feed.domain.PollConfig.SIMPLES);
				return withRepostedFlag.withPoll(new PollView(options, perOption,
					myVotes.getOrDefault(post.id().value(), List.of()), total, config.multipleChoice(),
					config.endsAt()));
			})
			.map(view -> view.withMedia(mediaById))
			.toList();
	}

	/** O post citado por um repost com opinião, numa consulta só (a página costuma ter poucos). */
	private Map<String, Post> quotedPostsDoCatalogo(Set<String> quotedIds) {
		return postRepository.findByIds(quotedIds.stream().map(PostId::new).toList()).stream()
			.collect(Collectors.toMap(p -> p.id().value(), Function.identity()));
	}

}