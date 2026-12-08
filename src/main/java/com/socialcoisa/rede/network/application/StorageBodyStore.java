package com.socialcoisa.rede.network.application;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import org.springframework.lang.Nullable;

import com.socialcoisa.rede.network.application.port.out.StorageCatalogRepository;
import com.socialcoisa.rede.network.domain.StorageObject;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Os corpos que <b>este</b> Control Plane guarda no próprio disco, e a decifra do envelope.
 *
 * <p>Na fase 1 o CP faz o papel do primeiro nó: ele recebe o corpo no upload e o relê no download e
 * na varredura. Isto aqui é só isso — o caminho do arquivo, a conferência de tamanho na leitura e a
 * decifra. A gravação continua no catálogo, que é quem decide o que vira réplica.</p>
 */
final class StorageBodyStore {

	/** Onde este Control Plane guarda o corpo que ele mesmo recebeu. */
	private final String storageRoot;

	/** Envelope do corpo (brief §10). Nulo = instalação sem chave; o corpo é guardado em claro. */
	@Nullable
	private final EnvelopeBodyCrypto envelope;

	StorageBodyStore(String storageRoot, @Nullable EnvelopeBodyCrypto envelope) {
		this.storageRoot = storageRoot;
		this.envelope = envelope;
	}

	/**
	 * Onde este Control Plane guarda o corpo que ele mesmo recebeu (papel de primeiro nó, fase 1).
	 */
	Path bodyPath(String objectId) {
		// O id vem do catálogo, mas ainda assim é validado: um id com "/" ou ".." escreveria fora do
		// diretório autorizado, e o diretório de storage é do participante.
		if (!objectId.matches("[A-Za-z0-9_-]{1,40}")) {
			throw new ApiException(400, "STORAGE_OBJECT_ID_INVALID", "Identificador de objeto invalido.");
		}
		return root().resolve(objectId);
	}

	Path root() {
		Path root = Path.of(storageRoot);
		try {
			return Files.createDirectories(root);
		}
		catch (IOException unusable) {
			throw new ApiException(500, "STORAGE_ROOT_UNAVAILABLE", "Diretorio de armazenamento indisponivel.");
		}
	}

	/**
	 * Abre o corpo depois de conferir que ele tem o tamanho que o catálogo promete.
	 *
	 * <p>O download responde com o {@code Content-Length} medido no upload. Servir um arquivo
	 * truncado com esse comprimento é um 200 que se rompe no fim — e o cliente não tem como saber
	 * se perdeu bytes da rede ou do disco. Divergência de tamanho responde 410, com os dois números
	 * no erro; divergência de conteúdo com o mesmo tamanho é o que a varredura encontra pelo
	 * sha-256, não o caminho de download.</p>
	 */
	InputStream openVerified(Path body, Optional<StorageObject> object) {
		try {
			long size = Files.size(body);
			Long expected = object.map(StorageObject::bytes).orElse(null);
			if (expected != null) {
				if (envelope != null && envelope.isEnvelope(body)) {
					// Corpo cifrado: o arquivo carrega cabeçalho do envelope + tag do GCM, e o tamanho
					// prometido é o do texto claro. Comparar os dois diretamente daria 410 em todo
					// objeto cifrado. O que se confere aqui é que o arquivo não é MENOR do que o
					// possível para o tamanho prometido: truncamento aparece, e a integridade real é a
					// tag do GCM, conferida ao fim do fluxo.
					long minimo = expected + EnvelopeBodyCrypto.headerBytes() + 16;
					if (size < minimo) {
						throw new ApiException(410, "STORAGE_BODY_SIZE_MISMATCH",
							"O corpo cifrado tem " + size + " bytes, menos que o minimo " + minimo
								+ " para o objeto de " + expected + " bytes.");
					}
				}
				else if (expected != size) {
					throw new ApiException(410, "STORAGE_BODY_SIZE_MISMATCH",
						"O corpo tem " + size + " bytes, mas o catalogo registra " + expected + ".");
				}
			}
			if (envelope != null) {
				// Envelope = DEK própria deste objeto. Arquivo em claro (gravado antes da chave)
				// continua legível: ligar o envelope não pode reprovar o que já existe.
				return envelope.isEnvelope(body) ? envelope.decrypt(body) : Files.newInputStream(body);
			}
			return Files.newInputStream(body);
		}
		catch (IOException unreadable) {
			throw new ApiException(410, "STORAGE_BODY_MISSING",
				"O catalogo registra a copia, mas o corpo nao esta neste no.");
		}
	}

	/**
	 * Abre o corpo da réplica local pelo leitor do {@code NodeBodyStore}, conferindo o tamanho do que
	 * ele <b>entrega</b> — já decifrado.
	 *
	 * <p>A conferência é sobre o fluxo decifrado, não sobre o arquivo: o arquivo cifrado é maior que o
	 * objeto (cabeçalho `ENOISENC1` + tag), então medir o arquivo daria 410 em toda réplica cifrada.
	 * Aqui o tamanho medido é o do texto claro, que é justamente o que o catálogo promete.</p>
	 */
	InputStream openVerifiedDecifrado(NodeBodyStore store, Optional<StorageObject> object) {
		InputStream clear;
		try {
			clear = store.read(object.map(StorageObject::id).orElse(null));
		}
		catch (IOException unreadable) {
			throw new ApiException(410, "STORAGE_BODY_MISSING",
				"O catalogo registra a copia, mas o corpo nao esta neste no.");
		}
		Long expected = object.map(StorageObject::bytes).orElse(null);
		if (expected == null) {
			return clear;
		}
		// Confere o tamanho ANTES de entregar o fluxo, sem reter o objeto: o arquivo local já está no
		// disco, então a conferência é o tamanho medido no disco MENOS o que o cabeçalho cifrado e a
		// tag do GCM acrescentam — do mesmo jeito que o caminho do envelope confere o arquivo. O que
		// percorre o fluxo e segura o objeto na memória não é opção: o teto é 5 GiB.
		try {
			long textoClaro = store.plainBytesOf(object.map(StorageObject::id).orElse(null));
			if (textoClaro != expected) {
				throw new ApiException(410, "STORAGE_BODY_SIZE_MISMATCH",
					"O corpo tem " + textoClaro + " bytes, mas o catalogo registra " + expected + ".");
			}
		}
		catch (IOException semTamanho) {
			throw new ApiException(410, "STORAGE_BODY_MISSING",
				"O catalogo registra a copia, mas o corpo nao esta neste no.");
		}
		// O contador fica de guarda mesmo assim: se o arquivo tiver o tamanho certo mas a decifra
		// entregar mais que o prometido, o cliente não recebe o excedente.
		return new TamanhoConferido(clear, expected);
	}

	private static final class TamanhoConferido extends java.io.FilterInputStream {

		private final long limite;
		private long entregues;

		TamanhoConferido(InputStream fonte, long limite) {
			super(fonte);
			this.limite = limite;
		}

		@Override
		public int read() throws IOException {
			int byteLido = super.read();
			if (byteLido >= 0) {
				excedeu(1);
			}
			return byteLido;
		}

		@Override
		public int read(byte[] buffer, int inicio, int tamanho) throws IOException {
			int lidos = super.read(buffer, inicio, tamanho);
			if (lidos > 0) {
				excedeu(lidos);
			}
			return lidos;
		}

		private void excedeu(int bytes) throws IOException {
			entregues += bytes;
			if (entregues > limite) {
				throw new IOException("corpo maior que os " + limite + " bytes registrados no catalogo");
			}
		}
	}

}
