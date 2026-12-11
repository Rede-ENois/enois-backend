package com.socialcoisa.rede.notifications.application;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.socialcoisa.rede.communities.application.port.out.CommunityRepository;
import com.socialcoisa.rede.feed.application.port.out.PostRepository;
import com.socialcoisa.rede.feed.domain.Post;
import com.socialcoisa.rede.feed.domain.PostId;
import com.socialcoisa.rede.notifications.application.port.out.NotificationPreferenceRepository;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;
import com.socialcoisa.rede.profile.domain.UserProfile;
import com.socialcoisa.rede.shared.blocks.BlockedUsersReader;
import com.socialcoisa.rede.shared.outbox.OutboxEventHandler;
import com.socialcoisa.rede.shared.sanctions.SanctionGateReader;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Publicação em comunidade favorita (#1282): avisa quem ligou o opt-in e favoritou a comunidade.
 *
 * <p>Um lote por evento (mesmo desenho do {@code NotificadorProjetoComunidade}): o payload carrega o
 * cursor {@code afterUserId} e, quando o lote enche, o próprio evento é reenfileirado a partir do
 * último id entregue. O aviso é agrupado por comunidade e postagem ({@code createCounted}): três
 * posts seguidos viram "3 novas publicações em X" em vez de três avisos.</p>
 */
@Component
class NotificadorPublicacaoComunidadeFavorita implements OutboxEventHandler {

	static final String KIND = "FAVORITE_COMMUNITY_POST";
	static final String EVENTO = "FavoriteCommunityPostPublished";
	private static final int TAMANHO_LOTE = 200;

	private final PostRepository posts;
	private final CommunityRepository comunidades;
	private final UserProfileRepository perfis;
	private final NotificationPreferenceRepository assinaturas;
	private final NotificationPreferenceService preferencias;
	private final NotificationService notifications;
	private final BlockedUsersReader bloqueios;
	private final SanctionGateReader sancoes;
	/** Desligado, o evento é consumido sem avisar ninguém: serve para parar o aviso sem deploy. */
	private final boolean ligado;
	private final com.socialcoisa.rede.feed.application.port.out.OutboxEventRepository outbox;
	private final ObjectMapper json;

	NotificadorPublicacaoComunidadeFavorita(PostRepository posts, CommunityRepository comunidades,
			UserProfileRepository perfis, NotificationPreferenceRepository assinaturas,
			NotificationPreferenceService preferencias, NotificationService notifications, BlockedUsersReader bloqueios,
			SanctionGateReader sancoes,
			@Value("${rede.notifications.favorite-community-posts:true}") boolean ligado,
			com.socialcoisa.rede.feed.application.port.out.OutboxEventRepository outbox, ObjectMapper json) {
		this.posts = posts;
		this.comunidades = comunidades;
		this.perfis = perfis;
		this.assinaturas = assinaturas;
		this.preferencias = preferencias;
		this.notifications = notifications;
		this.bloqueios = bloqueios;
		this.sancoes = sancoes;
		this.ligado = ligado;
		this.outbox = outbox;
		this.json = json;
	}

	@Override
	public void handle(String eventType, String aggregateId, String payload) {
		if (!EVENTO.equals(eventType)) return;
		if (!ligado) return;
		String cursor = cursor(payload);
		Post post = posts.findById(new PostId(aggregateId)).filter(Post::isActive)
			.filter(publicacao -> publicacao.communityId() != null && publicacao.channelId() == null)
			.orElse(null);
		if (post == null) return;
		var comunidade = comunidades.findById(post.communityId()).orElse(null);
		if (comunidade == null) return;
		UserProfile autor = perfis.findById(post.authorId().value())
			.filter(perfil -> !perfil.removed()).orElse(null);
		if (autor == null || sancoes.banned(autor.id())) return;
		List<String> lote = assinaturas.findFavoriteCommunityPostSubscriberIds(cursor, TAMANHO_LOTE);
		entregar(post, comunidade.id(), comunidade.name(), autor, lote);
		if (lote.size() == TAMANHO_LOTE) {
			outbox.append(EVENTO, aggregateId,
				json.writeValueAsString(Map.of("afterUserId", lote.getLast(), "postId", aggregateId)));
		}
	}

	private void entregar(Post post, String communityId, String nome, UserProfile autor, List<String> lote) {
		if (lote.isEmpty()) return;
		Set<String> favoritos = new LinkedHashSet<>(comunidades.favoriteMemberIds(communityId));
		Set<String> ativos = destinatariosAtivos(lote);
		Set<String> banidos = sancoes.bannedAmong(lote);
		String href = "/comunidades/" + communityId;
		String body = autor.name() + " publicou em " + nome + ".";
		String preview = NotificationPreview.of(post.content());
		for (String destinatario : lote) {
			if (destinatario.equals(autor.id()) || !favoritos.contains(destinatario) || !ativos.contains(destinatario)
					|| banidos.contains(destinatario)) continue;
			if (!preferencias.of(destinatario).favoriteCommunityPosts()
					|| preferencias.silences(destinatario, KIND)
					|| bloqueios.blockedBetween(autor.id(), destinatario)) continue;
			notifications.createCounted(destinatario, KIND, KIND + ":community:" + communityId, autor.id(),
				"Nova publicação em " + nome, body,
				count -> variasPublicacoes(autor.name(), nome, count), href, "Ver comunidade", preview);
		}
	}

	/** Várias pessoas ou vários posts no mesmo aviso de comunidade: o corpo conta as publicações. */
	private static String variasPublicacoes(String nomeAutor, String nomeComunidade, int count) {
		return count == 1 ? nomeAutor + " publicou em " + nomeComunidade + "."
			: count + " novas publicações em " + nomeComunidade + ".";
	}

	private Set<String> destinatariosAtivos(List<String> lote) {
		return perfis.identitiesOf(lote).stream()
			.filter(perfil -> !perfil.username().startsWith(UserProfile.REMOVED_USERNAME_PREFIX))
			.map(perfil -> perfil.id()).collect(Collectors.toSet());
	}

	private String cursor(String payload) {
		try {
			var raiz = json.readTree(payload);
			if (raiz == null || !raiz.isObject()) {
				throw new IllegalArgumentException(
					"Aviso de comunidade favorita: esperado objeto JSON com afterUserId textual.");
			}
			var cursor = raiz.path("afterUserId");
			if (!cursor.isString() || cursor.asString().length() > 255) {
				throw new IllegalArgumentException(
					"Aviso de comunidade favorita: afterUserId deve ser texto de até 255 caracteres.");
			}
			return cursor.asString();
		}
		catch (JacksonException invalido) {
			throw new IllegalArgumentException(
				"Aviso de comunidade favorita: esperado objeto JSON com afterUserId textual.", invalido);
		}
	}
}