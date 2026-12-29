package com.socialcoisa.rede.media.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import com.socialcoisa.rede.media.application.port.out.MediaObjectStore;

/**
 * O cache de leitura: a primeira leitura vai ao storage, a segunda sai da memória. O que não pode
 * ficar guardado (arquivo grande, pedaço de vídeo, tipo que não é mídia) continua indo ao storage.
 */
class MediaLeituraEmCacheTests {

	private static final byte[] PNG = { (byte) 0x89, 'P', 'N', 'G' };

	@Test
	void aSegundaLeituraDaMesmaFigurinhaNaoVaiAoStorage() {
		var store = new StoreDeMentira();
		var cache = cachePara(store);

		var primeira = cache.read("qa/media_1/file.png", null);
		var segunda = cache.read("qa/media_1/file.png", null);

		assertThat(primeira.length()).isEqualTo(PNG.length);
		assertThat(segunda.length()).isEqualTo(PNG.length);
		assertThat(store.leituras.get()).isEqualTo(1);
		assertThat(cache.quantidade()).isEqualTo(1);
	}

	@Test
	void oConteudoServidoDaMemoriaEAOArquivoInteiro() throws Exception {
		var store = new StoreDeMentira();
		var cache = cachePara(store);

		cache.read("qa/media_1/file.png", null);
		try (var corpo = cache.read("qa/media_1/file.png", null).body()) {
			assertThat(corpo.readAllBytes()).isEqualTo(PNG);
		}
		assertThat(store.leituras.get()).isEqualTo(1);
	}

	@Test
	void arquivoAcimaDoTetoContinuaVindoDoStorage() {
		var store = new StoreDeMentira();
		store.tamanho = MediaLeituraEmCache.MAX_BYTES + 1;
		var cache = cachePara(store);

		cache.read("qa/media_1/video.mp4", null);
		cache.read("qa/media_1/video.mp4", null);

		assertThat(store.leituras.get()).isEqualTo(2);
		assertThat(cache.quantidade()).isZero();
	}

	@Test
	void pedacoDeVideoRangeNaoPassaPeloCache() {
		var store = new StoreDeMentira();
		var cache = cachePara(store);

		cache.read("qa/media_1/video.mp4", "bytes=0-1023");
		cache.read("qa/media_1/video.mp4", "bytes=1024-2047");

		assertThat(store.leituras.get()).isEqualTo(2);
		assertThat(cache.quantidade()).isZero();
	}

	@Test
	void oQueNaoEMidiaNaoFicaNaMemoria() {
		var store = new StoreDeMentira();
		store.tipo = "application/pdf";
		var cache = cachePara(store);

		cache.read("qa/media_1/file.pdf", null);
		cache.read("qa/media_1/file.pdf", null);

		assertThat(store.leituras.get()).isEqualTo(2);
		assertThat(cache.quantidade()).isZero();
	}

	@Test
	void outroBucketNaoReaproveitaOQueJaEstavaGuardado() {
		var store = new StoreDeMentira();
		var daQa = new MediaLeituraEmCache(provedor(store), null, provedorVazio(), "bucket-qa", "qa/");
		var daProducao = new MediaLeituraEmCache(provedor(store), null, provedorVazio(), "bucket-producao", "qa/");

		String chave = "qa/media_1/file.png";
		daQa.read(chave, null);
		daProducao.read(chave, null);

		assertThat(store.leituras.get()).isEqualTo(2);
	}

	@Test
	void oSvgEntraNoCache() {
		assertThat(MediaLeituraEmCache.tipoEmCache("image/svg+xml")).isTrue();
		assertThat(MediaLeituraEmCache.tipoEmCache("image/gif")).isTrue();
		assertThat(MediaLeituraEmCache.tipoEmCache("video/mp4")).isTrue();
		assertThat(MediaLeituraEmCache.tipoEmCache("audio/mpeg")).isFalse();
		assertThat(MediaLeituraEmCache.tipoEmCache("application/octet-stream")).isFalse();
		assertThat(MediaLeituraEmCache.tipoEmCache(null)).isFalse();
	}

	@Test
	void assetNoFallbackPublicoEaLidoPeloCdnSemIrAoBucket() {
		var store = new StoreDeMentira();
		var assets = org.mockito.Mockito.mock(
			com.socialcoisa.rede.media.application.port.out.MediaAssetRepository.class);
		var asset = com.socialcoisa.rede.media.domain.MediaAsset.pending("media_fb", new com.socialcoisa.rede.feed.domain.UserId("u1"),
			"file.png", "image/png", PNG.length, "POST_IMAGE", "uploads/media_fb/file.png", "https://antigo/x.png",
			java.time.Instant.now(), java.time.Instant.now().plusSeconds(60),
			com.socialcoisa.rede.media.domain.MediaStorageProvider.S3);
		asset.markFallbackStored("uploads/media_fb/file.png", "abc", "https://cdn.jsdelivr.net/gh/Rede-ENois/public-assets@abc/uploads/media_fb/file.png",
			java.time.Instant.now(), "sha");
		org.mockito.Mockito.when(assets.findByObjectKey("uploads/media_fb/file.png"))
			.thenReturn(java.util.Optional.of(asset));
		var leiturasFallback = new AtomicInteger();
		var fallback = new com.socialcoisa.rede.media.application.port.out.PublicImageFallback() {
			@Override
			public boolean available() {
				return true;
			}

			@Override
			public StoredImage store(String objectKey, String mimeType, byte[] bytes) {
				throw new UnsupportedOperationException();
			}

			@Override
			public StoredObject read(String cdnUrl) {
				org.assertj.core.api.Assertions.assertThat(cdnUrl).contains("@abc/");
				leiturasFallback.incrementAndGet();
				return new StoredObject(PNG, "image/png");
			}
		};
		var fabrica = new StaticListableBeanFactory();
		fabrica.addBean("store", store);
		fabrica.addBean("fallback", fallback);
		var cache = new MediaLeituraEmCache(fabrica.getBeanProvider(MediaObjectStore.class), assets,
			fabrica.getBeanProvider(com.socialcoisa.rede.media.application.port.out.PublicImageFallback.class),
			"bucket-de-teste", "qa/");

		var lido = cache.read("uploads/media_fb/file.png", null);

		try (var corpo = lido.body()) {
			org.assertj.core.api.Assertions.assertThat(corpo.readAllBytes()).isEqualTo(PNG);
		}
		catch (java.io.IOException failure) {
			throw new IllegalStateException(failure);
		}
		org.assertj.core.api.Assertions.assertThat(store.leituras.get()).isZero();

		// A segunda leitura sai da memória: não chama CDN nem consulta o banco de novo.
		var segundo = cache.read("uploads/media_fb/file.png", null);
		try (var corpo = segundo.body()) {
			org.assertj.core.api.Assertions.assertThat(corpo.readAllBytes()).isEqualTo(PNG);
		}
		catch (java.io.IOException failure) {
			throw new IllegalStateException(failure);
		}
		org.assertj.core.api.Assertions.assertThat(leiturasFallback.get()).isEqualTo(1);
		org.mockito.Mockito.verify(assets, org.mockito.Mockito.times(1))
			.findByObjectKey("uploads/media_fb/file.png");
		org.assertj.core.api.Assertions.assertThat(cache.quantidade()).isEqualTo(1);
	}

	@Test
	void falhaRecenteNaoRepeteEsperaNoStorage() {
		var leituras = new AtomicInteger();
		MediaObjectStore store = new MediaObjectStore() {
			@Override
			public StoredObject read(String key, String range) {
				leituras.incrementAndGet();
				throw new IllegalStateException("objeto ausente");
			}

			@Override
			public void write(String key, String contentType, long length, java.io.InputStream body) {
				throw new UnsupportedOperationException();
			}
		};
		var cache = new MediaLeituraEmCache(provedor(store), null, provedorVazio(), "bucket-de-teste", "qa/");

		org.assertj.core.api.Assertions.assertThatThrownBy(() -> cache.read("qa/media_x/file.png", null))
			.isInstanceOf(IllegalStateException.class);
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> cache.read("qa/media_x/file.png", null))
			.isInstanceOf(com.socialcoisa.rede.shared.web.ApiException.class)
			.satisfies(error -> org.assertj.core.api.Assertions
				.assertThat(((com.socialcoisa.rede.shared.web.ApiException) error).status()).isEqualTo(404));
		org.assertj.core.api.Assertions.assertThat(leituras.get()).isEqualTo(1);
	}

	private static MediaLeituraEmCache cachePara(StoreDeMentira store) {
		return new MediaLeituraEmCache(provedor(store), null, provedorVazio(), "bucket-de-teste", "qa/");
	}

	private static org.springframework.beans.factory.ObjectProvider<com.socialcoisa.rede.media.application.port.out.PublicImageFallback> provedorVazio() {
		return new StaticListableBeanFactory().getBeanProvider(com.socialcoisa.rede.media.application.port.out.PublicImageFallback.class);
	}

	private static org.springframework.beans.factory.ObjectProvider<MediaObjectStore> provedor(
			MediaObjectStore store) {
		var fabrica = new StaticListableBeanFactory();
		fabrica.addBean("store", store);
		return fabrica.getBeanProvider(MediaObjectStore.class);
	}

	/** Um storage que conta as leituras e devolve um corpo novo a cada pedido. */
	private static final class StoreDeMentira implements MediaObjectStore {

		final AtomicInteger leituras = new AtomicInteger();
		long tamanho = PNG.length;
		String tipo = "image/png";
		final List<String> chaves = new ArrayList<>();

		@Override
		public StoredObject read(String key, String range) {
			leituras.incrementAndGet();
			chaves.add(key);
			byte[] corpo = new byte[(int) tamanho];
			for (int i = 0; i < corpo.length && i < PNG.length; i++) {
				corpo[i] = PNG[i];
			}
			return new StoredObject(new ByteArrayInputStream(corpo), tamanho, tipo, range, null);
		}

		@Override
		public void write(String key, String contentType, long length, java.io.InputStream body) {
			throw new UnsupportedOperationException("o cache so le");
		}
	}
}