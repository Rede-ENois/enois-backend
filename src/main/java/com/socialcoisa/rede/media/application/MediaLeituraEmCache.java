package com.socialcoisa.rede.media.application;

import java.io.ByteArrayInputStream;
import java.util.Locale;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import com.socialcoisa.rede.media.application.port.out.MediaObjectStore;

/**
 * A leitura de mídia que não muda leva um cache em memória na frente do storage.
 *
 * <p>É o que resolve a figurinha que demorava a carregar: o gateway do bucket responde em ~3 s por
 * arquivo (medido na qa em 01/12 — e até 67 s numa das tentativas) e cada figurinha virgem numa
 * página nova era um pedido ao bucket. Depois do primeiro pedido o arquivo sai da memória do pod.</p>
 *
 * <p>O que entra é só o que pode ficar: imagem ou vídeo, arquivo inteiro (sem `Range`) e até
 * {@value #MAX_BYTES} bytes — o teto de 256MB dá mais de mil figurinhas. GIF animado e SVG entram:
 * o arquivo gravado com uma chave nunca é reescrito (o envio de figurinha grava uma vez e publica),
 * e esse endereço é servido com `immutable`. Vídeo de post passa do teto e continua no storage.</p>
 *
 * <p>O cache se desliga sozinho quando o storage não é S3 (`MediaObjectStore` só existe nesse modo):
 * no ImageKit quem entrega o arquivo é o CDN dele, não este pod.</p>
 */
@Service
public class MediaLeituraEmCache {

	private static final Logger LOG = LoggerFactory.getLogger(MediaLeituraEmCache.class);

	/** Teto do arquivo guardado. Vídeo de post passa disso e continua vindo do storage. */
	static final long MAX_BYTES = 512L * 1024;
	/** No máximo 256MB, e nunca mais que 3.000 entradas. */
	static final long MAX_MEMORIA_BYTES = 256L * 1024 * 1024;
	static final int MAX_ENTRADAS = 3_000;
	/**
	 * Chave e prefixo do storage: letras, dígitos e `- _ . / = +` (as chaves que o S3 aceita e que o
	 * upload assinado gera). O que não casar não é mídia do catálogo e não entra no cache.
	 */
	private static final Pattern CHAVE_GUARDAVEL = Pattern.compile("^[A-Za-z0-9\\-_./=+]{1,512}$");

	private final ObjectProvider<MediaObjectStore> storeProvider;
	private final com.socialcoisa.rede.media.application.port.out.MediaAssetRepository assetRepository;
	private final ObjectProvider<com.socialcoisa.rede.media.application.port.out.PublicImageFallback> fallbackProvider;
	/** Tempo em que um objeto ausente fica marcado para não repetir a espera do storage. */
	private static final long FALHA_TTL_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(30);

	/** Prefixo do bucket: trocar de bucket não devolve arquivo guardado do anterior. */
	private final String namespace;
	private final Lru<Arquivo> guardados = new Lru<>(MAX_ENTRADAS, MAX_MEMORIA_BYTES);
	/** Leituras que falharam há pouco (objeto inexistente ou timeout): evita repetir o custo. */
	private final java.util.concurrent.ConcurrentHashMap<String, Long> falhas =
		new java.util.concurrent.ConcurrentHashMap<>();

	public MediaLeituraEmCache(ObjectProvider<MediaObjectStore> storeProvider,
			com.socialcoisa.rede.media.application.port.out.MediaAssetRepository assetRepository,
			ObjectProvider<com.socialcoisa.rede.media.application.port.out.PublicImageFallback> fallbackProvider,
			@org.springframework.beans.factory.annotation.Value("${rede.media.s3.bucket:}") String bucket,
			@org.springframework.beans.factory.annotation.Value("${rede.media.s3.prefix:}") String prefixo) {
		this.storeProvider = storeProvider;
		this.assetRepository = assetRepository;
		this.fallbackProvider = fallbackProvider;
		this.namespace = (prefixo == null ? "" : prefixo) + "|" + (bucket == null ? "" : bucket) + "|";
	}

	/** O objeto inteiro, da memória quando ele está lá; `Range` (player de vídeo) vai direto. */
	public MediaObjectStore.StoredObject read(String key, String range) {
		boolean podeCachear = range == null || range.isBlank();
		String cacheKey = namespace + key;
		// A memória vem antes do banco: imagem já vista sai sem consulta a media_assets.
		if (podeCachear) {
			Arquivo guardado = guardados.get(cacheKey);
			if (guardado != null) {
				return guardado.abrir();
			}
			if (emFalhaRecente(cacheKey)) {
				throw new com.socialcoisa.rede.shared.web.ApiException(404, "MEDIA_NOT_FOUND",
					"Midia nao encontrada.");
			}
		}
		try {
			// Objeto no fallback publico (GITHUB): o cdnUrl do asset aponta para o jsDelivr imutavel.
			// Ler pelo CDN entrega o mesmo arquivo e evita dizer "404" para quem so tem o id do asset.
			if (key != null && assetRepository != null && fallbackProvider != null) {
				java.util.Optional<com.socialcoisa.rede.media.domain.MediaAsset> asset = assetRepository
					.findByObjectKey(key);
				if (asset.isPresent() && asset.get().storageProvider()
						== com.socialcoisa.rede.media.domain.MediaStorageProvider.GITHUB) {
					com.socialcoisa.rede.media.application.port.out.PublicImageFallback fallback =
						fallbackProvider.getIfAvailable();
					if (fallback == null) {
						throw new com.socialcoisa.rede.shared.web.ApiException(404, "MEDIA_NOT_FOUND",
							"Midia nao encontrada.");
					}
					com.socialcoisa.rede.media.application.port.out.PublicImageFallback.StoredObject remote =
						fallback.read(asset.get().cdnUrl());
					if (remote == null) {
						throw new com.socialcoisa.rede.shared.web.ApiException(404, "MEDIA_NOT_FOUND",
							"Midia nao encontrada.");
					}
					if (!podeCachear) {
						return new MediaObjectStore.StoredObject(new ByteArrayInputStream(remote.bytes()),
							remote.bytes().length, remote.contentType(), null, null);
					}
					if (podeGuardar(key, remote.bytes().length, remote.contentType())) {
						guardados.put(cacheKey, new Arquivo(remote.bytes(), remote.contentType()));
					}
					return new MediaObjectStore.StoredObject(new ByteArrayInputStream(remote.bytes()),
						remote.bytes().length, remote.contentType(), null, null);
				}
			}
			if (!podeCachear) {
				return store().read(key, range);
			}
			MediaObjectStore.StoredObject original = store().read(key, null);
			if (!podeGuardar(key, original.length(), original.contentType())) {
				return original;
			}
			byte[] bytes;
			try (var corpo = original.body()) {
				bytes = corpo.readNBytes((int) MAX_BYTES + 1);
			}
			catch (java.io.IOException falha) {
				// O corpo já foi consumido pela leitura do cache: quem serve é uma leitura nova.
				LOG.warn("media_cache_read_failed key={} cause={}", key, falha.toString());
				return store().read(key, null);
			}
			if (bytes.length > MAX_BYTES) {
				// Guarda-se o que fica abaixo do teto; o resto o storage serve do começo.
				return store().read(key, null);
			}
			Arquivo arquivo = new Arquivo(bytes, original.contentType());
			guardados.put(cacheKey, arquivo);
			return arquivo.abrir();
		}
		catch (RuntimeException failure) {
			if (podeCachear && !(failure instanceof com.socialcoisa.rede.shared.web.ApiException api
					&& api.status() == 503)) {
				registrarFalha(cacheKey);
			}
			throw failure;
		}
	}

	private boolean emFalhaRecente(String cacheKey) {
		Long quando = falhas.get(cacheKey);
		if (quando == null) {
			return false;
		}
		if (System.nanoTime() - quando < FALHA_TTL_NANOS) {
			return true;
		}
		falhas.remove(cacheKey, quando);
		return false;
	}

	private void registrarFalha(String cacheKey) {
		long agora = System.nanoTime();
		if (falhas.size() > 1024) {
			falhas.entrySet().removeIf(entrada -> agora - entrada.getValue() >= FALHA_TTL_NANOS);
		}
		falhas.put(cacheKey, agora);
	}

	private MediaObjectStore store() {
		MediaObjectStore store = storeProvider.getIfAvailable();
		if (store == null) {
			throw new com.socialcoisa.rede.shared.web.ApiException(503, "MEDIA_STORAGE_DISABLED",
				"Armazenamento de midia indisponivel.");
		}
		return store;
	}

	private static boolean podeGuardar(String key, long length, String contentType) {
		return key != null && CHAVE_GUARDAVEL.matcher(key).matches() && length > 0 && length <= MAX_BYTES
			&& tipoEmCache(contentType);
	}

	/**
	 * O tipo que o cache guarda. SVG aparece aqui de propósito: o `Content-Type` que sai na resposta
	 * é o do asset, e a defesa do SVG (CSP com `sandbox`) é do controller.
	 */
	static boolean tipoEmCache(String contentType) {
		if (contentType == null) {
			return false;
		}
		String tipo = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
		return tipo.startsWith("image/") || tipo.startsWith("video/");
	}

	/** Quantos arquivos estão guardados — métrica e testes. */
	public int quantidade() {
		return guardados.size();
	}

	/** Bytes guardados agora — métrica e testes. */
	public long bytes() {
		return guardados.bytes();
	}

	/** Um arquivo guardado: o conteúdo e o tipo que o storage declarou. */
	record Arquivo(byte[] bytes, String contentType) {

		MediaObjectStore.StoredObject abrir() {
			return new MediaObjectStore.StoredObject(new ByteArrayInputStream(bytes), bytes.length, contentType,
				null, null);
		}
	}

	/** Descarta pela entrada menos usada há mais tempo, por entradas e por bytes. */
	private static final class Lru<V> {

		private final int maxEntradas;
		private final long maxBytes;
		private final java.util.LinkedHashMap<String, V> mapa = new java.util.LinkedHashMap<>(256, 0.75f, true);
		private long bytes;

		Lru(int maxEntradas, long maxBytes) {
			this.maxEntradas = maxEntradas;
			this.maxBytes = maxBytes;
		}

		synchronized V get(String chave) {
			return mapa.get(chave);
		}

		synchronized void put(String chave, V valor) {
			V anterior = mapa.put(chave, valor);
			bytes += peso(valor) - peso(anterior);
			var it = mapa.entrySet().iterator();
			while ((mapa.size() > maxEntradas || bytes > maxBytes) && it.hasNext()) {
				bytes -= peso(it.next().getValue());
				it.remove();
			}
		}

		synchronized int size() {
			return mapa.size();
		}

		synchronized long bytes() {
			return bytes;
		}

		private static long peso(Object valor) {
			return valor instanceof Arquivo arquivo ? arquivo.bytes().length : 1;
		}
	}
}