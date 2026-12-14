package com.socialcoisa.rede.feed.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.socialcoisa.rede.feed.application.port.out.PostCommunityReader;
import com.socialcoisa.rede.feed.application.port.out.PostRepository;
import com.socialcoisa.rede.feed.domain.FeedTab;
import com.socialcoisa.rede.feed.domain.Post;
import com.socialcoisa.rede.feed.domain.PostId;
import com.socialcoisa.rede.feed.domain.PostType;
import com.socialcoisa.rede.feed.domain.UserId;

/**
 * Chamado #1335: post de comunidade aparecia fora dela no feed. A aba "Compartilhados por você"
 * lista o que a pessoa interagiu — o post da comunidade só entra para quem PARTICIPA dela.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InteractedFeedCommunityTests {

	private static final UserId LEITOR = new UserId("user_escopo_leitor");
	private static final Instant AGORA = Instant.parse("2026-12-14T12:00:00Z");

	@Mock private PostRepository posts;
	@Mock private PostCommunityReader comunidades;
	@Mock private FeedPageAssembler pages;
	@InjectMocks private GetFeedService feed;

	@Test
	void abaInteragidosDeixaDeForaAComunidadeDeQueNaoParticipa() {
		Post daComunidade = post("post_escopo_c1", "c_escopo_1");
		Post fora = post("post_escopo_g", null);
		when(posts.findActiveInteracted(eq(LEITOR), any(), anyInt())).thenReturn(List.of(daComunidade, fora));
		when(comunidades.byIds(any(), eq(LEITOR.value())))
			.thenReturn(Map.of("c_escopo_1", PostCommunityReader.communityRef("c_escopo_1", "De fora", false)));
		when(pages.enrich(any(), any())).thenAnswer(chamada -> ((List<Post>) chamada.getArgument(0)).stream()
			.map(PostView::from)
			.toList());
		when(pages.nextCursor(any(), anyInt())).thenReturn(null);

		FeedPage pagina = feed.getFeed(new GetFeedQuery(LEITOR, Optional.empty(), 10, FeedTab.INTERACTED));

		assertThat(pagina.items()).extracting(view -> view.id()).containsExactly(fora.id().value());
	}

	@Test
	void abaInteragidosMantemAPostagemDaComunidadeDeQueParticipa() {
		Post daComunidade = post("post_escopo_c2", "c_escopo_2");
		when(posts.findActiveInteracted(eq(LEITOR), any(), anyInt())).thenReturn(List.of(daComunidade));
		when(comunidades.byIds(any(), eq(LEITOR.value())))
			.thenReturn(Map.of("c_escopo_2", PostCommunityReader.communityRef("c_escopo_2", "Minha", true)));
		when(pages.enrich(any(), any())).thenAnswer(chamada -> ((List<Post>) chamada.getArgument(0)).stream()
			.map(PostView::from)
			.toList());
		when(pages.nextCursor(any(), anyInt())).thenReturn(null);

		FeedPage pagina = feed.getFeed(new GetFeedQuery(LEITOR, Optional.empty(), 10, FeedTab.INTERACTED));

		assertThat(pagina.items()).extracting(view -> view.id()).containsExactly(daComunidade.id().value());
	}

	private static Post post(String id, String communityId) {
		return Post.publish(new PostId(id), new UserId("user_escopo_autor"), PostType.INSIGHT, "Post do teste.",
			null, List.of(), List.of(), communityId, AGORA);
	}
}
