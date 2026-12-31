package com.socialcoisa.rede.traducao.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.socialcoisa.rede.feed.application.PostView;
import com.socialcoisa.rede.feed.application.port.in.GetPostUseCase;
import com.socialcoisa.rede.shared.web.ApiException;

@Tag("critico")
class TranslatePostServiceTests {

	private GetPostUseCase posts;
	private TranslationEngine engine;
	private ContentTranslationCache cache;
	private TranslatePostService service;
	private PostView post;

	@BeforeEach
	void setUp() {
		posts = mock(GetPostUseCase.class);
		engine = mock(TranslationEngine.class);
		cache = mock(ContentTranslationCache.class);
		service = new TranslatePostService(posts, engine, cache);
		post = mock(PostView.class);
		when(post.id()).thenReturn("post-1");
		when(posts.getPost("post-1", null)).thenReturn(post);
		when(engine.available()).thenReturn(true);
		when(cache.find(anyString())).thenReturn(Optional.empty());
	}

	@Test
	void traduzProsaEPreservaBlocoDeCodigoByteAByte() {
		String code = "```java\npublic String ola() { return \"Hello\"; }\n```";
		when(post.content()).thenReturn("Hello world!\n\n" + code + "\n\nSee you soon.");
		when(engine.translate(anyString(), eq("en"), eq("pt-BR")))
			.thenAnswer(call -> ((String) call.getArgument(0)).replace("Hello world!", "Olá mundo!")
				.replace("See you soon.", "Até logo."));

		PostTranslation result = service.translatePost("post-1", "pt-BR", null);

		assertThat(result.sourceLanguage()).isEqualTo("en");
		assertThat(result.targetLanguage()).isEqualTo("pt-BR");
		assertThat(result.content()).contains("Olá mundo!").contains("Até logo.").contains(code);
		assertThat(result.cached()).isFalse();
		ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
		verify(engine).translate(sent.capture(), eq("en"), eq("pt-BR"));
		assertThat(sent.getValue()).doesNotContain("public String ola").doesNotContain("\"Hello\"");
		assertThat(sent.getValue()).contains("[[[0]]]");
		verify(cache).save(anyString(), eq("POST"), eq("post-1"), eq("pt-BR"), anyString(), any());
	}

	@Test
	void traduzTambemOCorpoDoArtigo() {
		when(post.content()).thenReturn("Hello article title");
		when(post.articleBody()).thenReturn("Hello article body");
		when(engine.translate(anyString(), eq("en"), eq("pt-BR")))
			.thenAnswer(call -> ((String) call.getArgument(0)).replace("Hello", "Olá"));

		PostTranslation result = service.translatePost("post-1", "pt-BR", null);

		assertThat(result.content()).isEqualTo("Olá article title");
		assertThat(result.articleBody()).isEqualTo("Olá article body");
	}

	@Test
	void cachePorHashEvitaChamarOMotorDeNovo() {
		when(post.content()).thenReturn("Hello world");
		when(cache.find(anyString())).thenReturn(Optional.of(
			new ContentTranslationCache.CachedTranslation("en", "Olá mundo", null)));

		PostTranslation result = service.translatePost("post-1", "pt-BR", null);

		assertThat(result.content()).isEqualTo("Olá mundo");
		assertThat(result.cached()).isTrue();
		verify(engine, never()).translate(anyString(), anyString(), anyString());
	}

	@Test
	void hashDiferenteQuandoOConteudoMuda() {
		org.mockito.Mockito.doReturn("Hello world", "Hello world again").when(post).content();
		when(engine.translate(anyString(), eq("en"), eq("pt-BR"))).thenReturn("Olá mundo");

		service.translatePost("post-1", "pt-BR", null);
		service.translatePost("post-1", "pt-BR", null);
		ArgumentCaptor<String> calls = ArgumentCaptor.forClass(String.class);
		verify(cache, org.mockito.Mockito.times(2)).find(calls.capture());
		assertThat(calls.getAllValues().get(0)).isNotEqualTo(calls.getAllValues().get(1));
	}

	@Test
	void postJaNoIdiomaDeDestinoNaoChamaOMotor() {
		when(post.content()).thenReturn("Olá, tudo bem com você?");

		PostTranslation result = service.translatePost("post-1", "pt-BR", null);

		assertThat(result.content()).isEqualTo("Olá, tudo bem com você?");
		assertThat(result.cached()).isTrue();
		verify(engine, never()).translate(anyString(), anyString(), anyString());
	}

	@Test
	void motorDesligadoResponde503() {
		when(post.content()).thenReturn("Hello world");
		when(engine.available()).thenReturn(false);

		assertThatThrownBy(() -> service.translatePost("post-1", "pt-BR", null))
			.isInstanceOf(ApiException.class)
			.satisfies(error -> {
				ApiException api = (ApiException) error;
				assertThat(api.status()).isEqualTo(503);
				assertThat(api.code()).isEqualTo("TRANSLATION_UNAVAILABLE");
			});
	}

	@Test
	void traducaoQuePerdeTokenProtegidoERecusada() {
		when(post.content()).thenReturn("Hello `public class X` world");
		when(engine.translate(anyString(), eq("en"), eq("pt-BR"))).thenReturn("Olá mundo");

		assertThatThrownBy(() -> service.translatePost("post-1", "pt-BR", null))
			.isInstanceOf(ApiException.class)
			.satisfies(error -> {
				ApiException api = (ApiException) error;
				assertThat(api.status()).isEqualTo(502);
				assertThat(api.code()).isEqualTo("TRANSLATION_FAILED");
			});
		verify(cache, never()).save(anyString(), anyString(), anyString(), anyString(), anyString(), any());
	}

	@Test
	void idiomaDeDestinoInvalidoResponde400AntesDeLerOPost() {
		assertThatThrownBy(() -> service.translatePost("post-1", "fr", null))
			.isInstanceOf(ApiException.class)
			.satisfies(error -> {
				ApiException api = (ApiException) error;
				assertThat(api.status()).isEqualTo(400);
				assertThat(api.code()).isEqualTo("INVALID_TARGET_LANGUAGE");
			});
		verify(posts, never()).getPost(anyString(), any());
	}
}
