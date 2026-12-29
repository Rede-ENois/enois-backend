package com.socialcoisa.rede.feed.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.feed.application.port.out.PostRepository;
import com.socialcoisa.rede.feed.domain.AuthorIdentity;
import com.socialcoisa.rede.feed.domain.Post;
import com.socialcoisa.rede.feed.domain.PostId;
import com.socialcoisa.rede.feed.domain.PostType;
import com.socialcoisa.rede.shared.sanctions.SanctionGateReader;

/** A listagem pública filtra autor banido em lote, nunca uma consulta por post da página. */
class GetPublicPostsServiceTests {

	@Test
	void paginaFiltraBanidosComUmaConsultaEmLote() {
		PostRepository posts = mock(PostRepository.class);
		SanctionGateReader sanctions = mock(SanctionGateReader.class);
		Instant base = Instant.parse("2026-12-29T12:00:00Z");
		when(posts.findPubliclyReadable(any(), any(), anyInt())).thenReturn(List.of(
			post("post_1", "user_1", base),
			post("post_2", "user_2", base.minusSeconds(1)),
			post("post_3", "user_3", base.minusSeconds(2))));
		when(sanctions.bannedAmong(anyCollection())).thenReturn(Set.of("user_2"));

		var service = new GetPublicPostsService(posts, sanctions);
		var page = service.listPublicPosts(null, null, 10);

		assertThat(page.items()).extracting(link -> link.id()).containsExactly("post_1", "post_3");
		verify(sanctions).bannedAmong(anyCollection());
		verify(sanctions, never()).banned(any());
	}

	private static Post post(String id, String authorId, Instant createdAt) {
		return Post.publish(new PostId(id), new com.socialcoisa.rede.feed.domain.UserId(authorId), PostType.INSIGHT,
			"conteudo", null, List.of(), List.of(), null, createdAt, AuthorIdentity.SOCIAL);
	}
}
