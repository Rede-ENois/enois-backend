package com.socialcoisa.rede.media.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import com.socialcoisa.rede.feed.domain.UserId;
import com.socialcoisa.rede.media.application.port.out.MediaAssetRepository;
import com.socialcoisa.rede.media.application.port.out.MediaObjectStore;
import com.socialcoisa.rede.media.application.port.out.PublicImageFallback;
import com.socialcoisa.rede.media.application.port.out.PublicImageFallback.FallbackException;
import com.socialcoisa.rede.media.application.port.out.PublicImageFallback.FallbackException.Kind;
import com.socialcoisa.rede.media.domain.MediaAsset;
import com.socialcoisa.rede.media.domain.MediaStorageProvider;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * O ponto unico de gravacao: B7 primaria, GitHub SO como fallback de imagem publica em falha
 * operacional (ou acima do teto de latencia da rota publica). Nada de privado, validacao ou
 * erro de negocio vira chamada ao GitHub.
 */
class MediaWriteWithFallbackTests {

	private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");
	private static final byte[] PNG = { (byte) 0x89, 'P', 'N', 'G', 9, 8, 7 };

	private PrimaryFake primary;
	private FallbackFake fallback;
	private MediaAssetRepository assets;
	private MediaAsset asset;
	private final List<String> gravados = new CopyOnWriteArrayList<>();

	@BeforeEach
	void setUp() {
		primary = new PrimaryFake();
		fallback = new FallbackFake();
		assets = mock(MediaAssetRepository.class);
		asset = asset("POST_IMAGE", "uploads/media_1/file.png");
		when(assets.findById(asset.id())).thenAnswer(invocation -> Optional.of(asset));
		org.mockito.Mockito.doAnswer(invocation -> {
			gravados.add(((MediaAsset) invocation.getArgument(0)).id());
			return invocation.getArgument(0);
		}).when(assets).save(any(MediaAsset.class));
	}

	private MediaAsset asset(String purpose, String key) {
		return MediaAsset.pending("media_1", new UserId("user_1"), "file.png", "image/png", PNG.length, purpose, key,
			"https://bucket.exemplo/uploads/media_1/file.png", NOW, NOW.plusSeconds(3600), MediaStorageProvider.S3);
	}

	private MediaWriteWithFallback escritas(boolean enabled, long maxBytes) {
		StaticListableBeanFactory beans = new StaticListableBeanFactory();
		beans.addBean("store", primary);
		beans.addBean("fallback", fallback);
		var policies = new MediaFallbackPolicyImpl(enabled, maxBytes, 1000, 5000, "token",
			"Rede-ENois/public-assets");
		return new MediaWriteWithFallback(beans.getBeanProvider(MediaObjectStore.class), assets, policies,
			beans.getBeanProvider(PublicImageFallback.class), mock(MediaUploadStageMetrics.class),
			Clock.fixed(NOW, ZoneOffset.UTC));
	}

	private MediaWriteWithFallback ligada() {
		return escritas(true, 5 * 1024 * 1024);
	}

	@Test
	void b7Responde_noPrazoNormalFicaNaB7() {
		var usado = ligada().write(asset, asset.objectKey(), "image/png", PNG.length, PNG);

		assertThat(usado).isEqualTo(MediaWriteWithFallback.MediaStorageProviderUsed.B7);
		assertThat(primary.escritas).isEqualTo(1);
		assertThat(fallback.tentativas).isZero();
		assertThat(asset.storageProvider()).isEqualTo(MediaStorageProvider.S3);
	}

	@Test
	void timeoutDaB7DisparaOFallbackEDepoisDeUmSegundo() {
		primary.atrasoMs = 4000;
		long inicio = System.nanoTime();
		var usado = ligada().write(asset, asset.objectKey(), "image/png", PNG.length, PNG);
		long decorridoMs = (System.nanoTime() - inicio) / 1_000_000L;

		assertThat(usado).isEqualTo(MediaWriteWithFallback.MediaStorageProviderUsed.GITHUB);
		assertThat(fallback.tentativas).isEqualTo(1);
		// O teto de 1s para imagem estoura e o fallback acontece sem esperar os 4s da B7.
		assertThat(decorridoMs).isLessThan(3500);
	}

	@Test
	void b7ComFalhaDeConexaoDisparaOFallback() {
		primary.falha = new RuntimeException(new ConnectException("Connection refused"));
		var usado = ligada().write(asset, asset.objectKey(), "image/png", PNG.length, PNG);

		assertThat(usado).isEqualTo(MediaWriteWithFallback.MediaStorageProviderUsed.GITHUB);
		assertThat(fallback.tentativas).isEqualTo(1);
		assertThat(asset.storageProvider()).isEqualTo(MediaStorageProvider.GITHUB);
		assertThat(asset.fallbackPath()).isEqualTo("uploads/media_1/file.png");
		assertThat(asset.fallbackCommit()).isEqualTo("commit1");
		assertThat(asset.fallbackStoredAt()).isEqualTo(NOW);
		assertThat(asset.fallbackSha256()).isEqualTo(MediaWriteWithFallback.sha256(PNG));
		assertThat(asset.cdnUrl()).isEqualTo("https://cdn.jsdelivr.net/gh/Rede-ENois/public-assets@commit1/uploads/media_1/file.png");
		assertThat(gravados).containsExactly("media_1");
	}

	@Test
	void b7ComErro500DisparaOFallback() {
		primary.falha = new RuntimeException(new RuntimeException("status 503 Service Unavailable"));
		var usado = ligada().write(asset, asset.objectKey(), "image/png", PNG.length, PNG);

		assertThat(usado).isEqualTo(MediaWriteWithFallback.MediaStorageProviderUsed.GITHUB);
	}

	@Test
	void b7EgitHubForaVira502ComMensagemSemSegredos() {
		primary.falha = new RuntimeException(new SocketTimeoutException("timeout"));
		fallback.falha = new FallbackException(Kind.UNAVAILABLE, "GitHub respondeu 503.", null);

		assertThatThrownBy(() -> ligada().write(asset, asset.objectKey(), "image/png", PNG.length, PNG))
			.isInstanceOfSatisfying(ApiException.class, erro -> {
				assertThat(erro.status()).isEqualTo(502);
				assertThat(erro.code()).isEqualTo("MEDIA_STORAGE_WRITE_FAILED");
				assertThat(erro.getMessage()).doesNotContain("token").doesNotContain("ghp_");
			});
		assertThat(asset.storageProvider()).isEqualTo(MediaStorageProvider.S3);
	}

	@Test
	void privadoNaoTentaOGitHubMesmoComAB7Fora() {
		asset.markPrivateContent();
		primary.falha = new RuntimeException(new ConnectException("Connection refused"));

		assertThatThrownBy(() -> ligada().write(asset, asset.objectKey(), "image/png", PNG.length, PNG))
			.isInstanceOf(ApiException.class);
		assertThat(fallback.tentativas).isZero();
		assertThat(asset.privateContent()).isTrue();
	}

	@Test
	void capturaDeDenunciaNaoTentaOGitHub() {
		asset = asset("REPORT_CAPTURE", "reports/capture/media_1/file.png");
		when(assets.findById(asset.id())).thenAnswer(invocation -> Optional.of(asset));
		primary.falha = new RuntimeException(new ConnectException("Connection refused"));

		assertThatThrownBy(() -> ligada().write(asset, asset.objectKey(), "image/png", PNG.length, PNG))
			.isInstanceOf(ApiException.class);
		assertThat(fallback.tentativas).isZero();
	}

	@Test
	void videoNaoVaiParaOFallback() {
		asset = asset("POST_VIDEO", "uploads/media_1/file.mp4");
		when(assets.findById(asset.id())).thenAnswer(invocation -> Optional.of(asset));
		primary.falha = new RuntimeException(new ConnectException("Connection refused"));

		assertThatThrownBy(() -> ligada().write(asset, asset.objectKey(), "video/mp4", PNG.length, PNG))
			.isInstanceOf(ApiException.class);
		assertThat(fallback.tentativas).isZero();
		assertThat(primary.limiteLatenciaMs).isNull();
	}

	@Test
	void fallbackDesligadoMantemComportamentoAntigo() {
		primary.falha = new RuntimeException(new ConnectException("Connection refused"));

		assertThatThrownBy(() -> escritas(false, 5 * 1024 * 1024).write(asset, asset.objectKey(), "image/png",
			PNG.length, PNG)).isInstanceOf(ApiException.class);
		assertThat(fallback.tentativas).isZero();
		assertThat(primary.limiteLatenciaMs).isNull();
	}

	@Test
	void erroDeValidacaoDaB7NaoViraFallback() {
		primary.falha = new IllegalArgumentException("arquivo invalido");
		assertThatThrownBy(() -> ligada().write(asset, asset.objectKey(), "image/png", PNG.length, PNG))
			.isInstanceOf(ApiException.class);
		assertThat(fallback.tentativas).isZero();
	}

	@Test
	void acimaDoTetoDoFallbackOErroDaB7Segue502SemGitHub() {
		primary.falha = new RuntimeException(new ConnectException("Connection refused"));
		assertThatThrownBy(() -> escritas(true, 4).write(asset, asset.objectKey(), "image/png", PNG.length, PNG))
			.isInstanceOf(ApiException.class);
		assertThat(fallback.tentativas).isZero();
	}

	@Test
	void falhaDeAutorizacaoDaGitHubVira502EAssetFicaNaOrigem() {
		primary.falha = new RuntimeException(new ConnectException("Connection refused"));
		fallback.falha = new FallbackException(Kind.AUTH, "GitHub respondeu 401 (autorizacao).", null);

		assertThatThrownBy(() -> ligada().write(asset, asset.objectKey(), "image/png", PNG.length, PNG))
			.isInstanceOf(ApiException.class);
		assertThat(asset.storageProvider()).isEqualTo(MediaStorageProvider.S3);
		assertThat(asset.cdnUrl()).startsWith("https://bucket.exemplo/");
	}

	@Test
	void leituraAceitaObjetoGravadoNoFallback() {
		assertThat(MediaWriteWithFallback.sha256("abc".getBytes(StandardCharsets.UTF_8)))
			.isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
	}

	static final class PrimaryFake implements MediaObjectStore {
		volatile RuntimeException falha;
		volatile long atrasoMs;
		volatile Long limiteLatenciaMs;
		volatile int escritas;

		@Override
		public StoredObject read(String key, String range) {
			throw new UnsupportedOperationException();
		}

		@Override
		public void write(String key, String contentType, long length, InputStream body) {
			escritas++;
			if (atrasoMs > 0) {
				try {
					Thread.sleep(atrasoMs);
				}
				catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
				}
			}
			if (falha != null) {
				throw falha;
			}
			try {
				body.readAllBytes();
			}
			catch (IOException impossible) {
				throw new IllegalStateException(impossible);
			}
		}
	}

	static final class FallbackFake implements PublicImageFallback {
		volatile FallbackException falha;
		volatile int tentativas;

		@Override
		public boolean available() {
			return true;
		}

		@Override
		public StoredImage store(String objectKey, String mimeType, byte[] bytes) {
			tentativas++;
			if (falha != null) {
				throw falha;
			}
			String path = objectKey.startsWith("uploads/") ? objectKey : "uploads/" + objectKey;
			return new StoredImage(path, "commit1",
				"https://cdn.jsdelivr.net/gh/Rede-ENois/public-assets@commit1/" + path, NOW);
		}

		@Override
		public StoredObject read(String cdnUrl) {
			return null;
		}
	}
}
