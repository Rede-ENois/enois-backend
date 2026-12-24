package com.socialcoisa.rede.media.application.port.out;

import java.time.Instant;

/**
 * Fallback PUBLICO de escrita: grava a imagem num repositorio GitHub publico e devolve a URL
 * imutavel do jsDelivr apontando para o commit criado.
 *
 * <p>So e chamado pelo caminho de escrita depois que {@link MediaFallbackPolicy} aprovou o
 * objeto. Nenhuma credencial do GitHub cruza esta fronteira — o cliente HTTP do adapter guarda o
 * token e nunca o devolve em excecao, log ou resposta.</p>
 */
public interface PublicImageFallback {

	/** Fallback ligado e com credencial valida para tentar uma escrita. */
	boolean available();

	/**
	 * Grava a imagem e devolve o identificador imutavel (commit + caminho + URL do CDN).
	 *
	 * @throws FallbackException quando a gravacao nao pode ser feita (auth, limite, conexao...)
	 */
	StoredImage store(String objectKey, String mimeType, byte[] bytes);

	/** Julgar uma URL do fallback e' trabalho do proprio adapter; serve para leitura e exclusao. */
	record StoredImage(String path, String commitSha, String cdnUrl, Instant storedAt) {
	}

	/**
	 * Le o objeto de uma URL do fallback (so URLs do CDN configurado sao aceitas; qualquer outra
	 * devolve null). Usado pela leitura publica quando o asset foi gravado no fallback.
	 */
	StoredObject read(String cdnUrl);

	record StoredObject(byte[] bytes, String contentType) {
	}

	class FallbackException extends RuntimeException {

		public enum Kind {
			/** 401/403: token ausente, invalido ou sem permissao no repositorio. */
			AUTH,
			/** 403/429 com limite de taxa esgotado. */
			RATE_LIMITED,
			/** Conexao/DNS/timeout com o GitHub ou jsDelivr. */
			CONNECTION,
			/** 5xx do GitHub. */
			UNAVAILABLE,
			/** Arquivo recusado pelo GitHub (422/413) ou maior que o teto permitido. */
			REJECTED,
			/** Nome ja existente no repositorio: nunca sobrescrevemos. */
			CONFLICT,
			/** Qualquer outra falha. */
			OTHER
		}

		private final Kind kind;

		public FallbackException(Kind kind, String message, Throwable cause) {
			super(message, cause);
			this.kind = kind;
		}

		public Kind kind() {
			return kind;
		}
	}
}
