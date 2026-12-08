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
		var daQa = new MediaLeituraEmCache(provedor(store), "bucket-qa", "qa/");
		var daProducao = new MediaLeituraEmCache(provedor(store), "bucket-producao", "qa/");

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

	private static MediaLeituraEmCache cachePara(StoreDeMentira store) {
		return new MediaLeituraEmCache(provedor(store), "bucket-de-teste", "qa/");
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