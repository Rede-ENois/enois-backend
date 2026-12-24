package com.socialcoisa.rede.media.adapters.out.storage;

import java.util.Locale;
import java.util.concurrent.TimeoutException;

/**
 * Falha ao gravar um objeto no storage primario (B7/S3).
 *
 * <p>Carrega a classificacao que o fallback publico usa para decidir se pode tentar o GitHub
 * (ver {@link com.socialcoisa.rede.media.application.port.out.MediaFallbackPolicy}): so falhas
 * operacionais — timeout, conexao, indisponibilidade, 5xx, limite de tempo local — sao elegiveis.
 * Validacao, permissao, arquivo invalido e recusa de negocio nunca sao.</p>
 */
public class MediaPrimaryStorageException extends RuntimeException {

	public enum Kind {
		/** Tempo esgotado esperando a B7 (HTTP ou limite local de latencia). */
		TIMEOUT,
		/** Conexao recusada, resetada, DNS, socket — a B7 nao respondeu. */
		CONNECTION,
		/** 5xx ou servico indisponivel. */
		UNAVAILABLE,
		/** 4xx de autorizacao/permissoes — nao e transitorio. */
		AUTH,
		/** Recusa do gateway que nao se repete com o mesmo corpo (ex.: 413, 400, checksum). */
		REJECTED,
		/** Qualquer falha nao classificada: NAO elegivel para fallback. */
		OTHER
	}

	private final Kind kind;

	MediaPrimaryStorageException(Kind kind, String message, Throwable cause) {
		super(message, cause);
		this.kind = kind;
	}

	public Kind kind() {
		return kind;
	}

	public boolean eligibleForFallback() {
		return kind == Kind.TIMEOUT || kind == Kind.CONNECTION || kind == Kind.UNAVAILABLE;
	}

	/** Classifica uma excecao qualquer vinda do SDK do S3/b7 pelo tipo e pelo status HTTP. */
	public static MediaPrimaryStorageException classify(RuntimeException failure) {
		if (failure instanceof MediaPrimaryStorageException primary) {
			return primary;
		}
		// 1) Status HTTP do b7 (S3Exception), quando vier.
		int status = httpStatus(failure);
		if (status > 0) {
			if (status >= 500 || status == 408 || status == 429) {
				Kind kind = status == 408 ? Kind.TIMEOUT : Kind.UNAVAILABLE;
				return new MediaPrimaryStorageException(kind, "B7 respondeu " + status, failure);
			}
			if (status == 401 || status == 403) {
				return new MediaPrimaryStorageException(Kind.AUTH, "B7 respondeu " + status, failure);
			}
			if (status >= 400) {
				return new MediaPrimaryStorageException(Kind.REJECTED, "B7 respondeu " + status, failure);
			}
		}
		// 2) Cadeia de causas: timeout/connection/reset de socket.
		for (Throwable current = failure; current != null; current = current.getCause()) {
			if (current instanceof TimeoutException || current instanceof java.net.SocketTimeoutException
				|| current instanceof java.net.http.HttpTimeoutException) {
				return new MediaPrimaryStorageException(Kind.TIMEOUT, "Timeout na gravacao da B7", failure);
			}
			if (current instanceof java.net.ConnectException || current instanceof java.net.UnknownHostException
				|| current instanceof java.net.SocketException || current instanceof java.io.IOException
				&& !(current instanceof java.io.FileNotFoundException)) {
				return new MediaPrimaryStorageException(Kind.CONNECTION, "Falha de conexao com a B7", failure);
			}
			String name = current.getClass().getSimpleName().toLowerCase(Locale.ROOT);
			String message = current.getMessage() == null ? "" : current.getMessage().toLowerCase(Locale.ROOT);
			if (name.contains("timeout") || message.contains("timed out") || message.contains("timeout")) {
				return new MediaPrimaryStorageException(Kind.TIMEOUT, "Timeout na gravacao da B7", failure);
			}
			if (name.contains("sdkclient") || name.contains("apicall") || message.contains("unable to execute http request")
				|| message.contains("connection reset") || message.contains("connection refused")
				|| message.contains("unknown host") || message.contains("broken pipe")) {
				return new MediaPrimaryStorageException(Kind.CONNECTION, "Falha de conexao com a B7", failure);
			}
			if (message.contains("service unavailable") || message.contains("internal error")
				|| message.contains("slow down") || message.contains("503") || message.contains("500")) {
				return new MediaPrimaryStorageException(Kind.UNAVAILABLE, "B7 indisponivel", failure);
			}
		}
		return new MediaPrimaryStorageException(Kind.OTHER, "Falha nao classificada da B7: "
			+ failure.getClass().getSimpleName(), failure);
	}

	/** Status HTTP em S3Exception (via metodo statusCode() ou reflexao no nome do campo). */
	private static int httpStatus(RuntimeException failure) {
		for (Throwable current = failure; current != null; current = current.getCause()) {
			try {
				java.lang.reflect.Method method = current.getClass().getMethod("statusCode");
				Object value = method.invoke(current);
				if (value instanceof Integer code) {
					return code;
				}
			}
			catch (ReflectiveOperationException|RuntimeException ignored) {
				// nao e S3Exception: segue para a proxima causa
			}
		}
		return 0;
	}
}
