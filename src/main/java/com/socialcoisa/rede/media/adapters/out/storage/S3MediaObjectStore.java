package com.socialcoisa.rede.media.adapters.out.storage;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;

import org.springframework.util.StringUtils;

import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

import com.socialcoisa.rede.media.application.port.out.MediaObjectStore;

/** Leitura/escrita do objeto no bucket — usada pelo proxy `/storage` do proprio app. */
class S3MediaObjectStore implements MediaObjectStore {

	private static final Duration DEFAULT_READ_TIMEOUT = Duration.ofMillis(4000);
	private static final Duration DEFAULT_READ_ATTEMPT_TIMEOUT = Duration.ofMillis(2500);

	private final S3Client client;
	private final String bucket;
	private final Duration readTimeout;
	private final Duration readAttemptTimeout;

	S3MediaObjectStore(S3Client client, String bucket) {
		this(client, bucket, DEFAULT_READ_TIMEOUT, DEFAULT_READ_ATTEMPT_TIMEOUT);
	}

	S3MediaObjectStore(S3Client client, String bucket, Duration readTimeout, Duration readAttemptTimeout) {
		this.client = client;
		this.bucket = bucket;
		// Um objeto inexistente no gateway da B7 pode segurar a resposta ate o timeout padrao do
		// cliente (~30s), com retentativas. A leitura publica nao pode prender a pagina do app:
		// corta cedo e deixa o cache de leitura negativo evitar repetir a espera a cada request.
		this.readTimeout = positive(readTimeout, DEFAULT_READ_TIMEOUT);
		this.readAttemptTimeout = positive(readAttemptTimeout, DEFAULT_READ_ATTEMPT_TIMEOUT);
	}

	private static Duration positive(Duration value, Duration fallback) {
		return value == null || value.isZero() || value.isNegative() ? fallback : value;
	}

	@Override
	public StoredObject read(String key, String range) {
		GetObjectRequest.Builder request = GetObjectRequest.builder().bucket(bucket).key(key)
			.overrideConfiguration(override -> override.apiCallTimeout(readTimeout)
				.apiCallAttemptTimeout(readAttemptTimeout));
		if (StringUtils.hasText(range)) {
			request.range(range);
		}
		ResponseInputStream<GetObjectResponse> body = client.getObject(request.build());
		GetObjectResponse response = body.response();
		return new StoredObject(body, response.contentLength() == null ? 0 : response.contentLength(),
			response.contentType(), response.contentRange(), response.eTag());
	}

	@Override
	public void write(String key, String contentType, long length, InputStream body) {
		// Bytes exatos do corpo em memoria e MD5 do conteudo como COLDEFESA contra o gateway b7cloud
		// gravar os bytes crus do `aws-chunked` em vez do arquivo (ver S3StorageConfig). O SDK so
		// manda checksum-trailer quando a API exige (WHEN_REQUIRED); aqui o corpo vai pelo
		// RequestBody.fromBytes, sem framing de checksum, e o MD5 vai no cabecalho Content-MD5
		// quando o gateway o aceita. Se o gateway validar, um corpo corrompido falha na hora; se
		// nao validar, o pior caso e o mesmo de antes (nada piora).
		byte[] bytes = bodyBytes(body);
		String contentMd5 = md5Base64(bytes);
		try {
			client.putObject(builder -> {
				builder.bucket(bucket).key(key).contentLength(length);
				if (StringUtils.hasText(contentType)) {
					builder.contentType(contentType);
				}
				if (contentMd5 != null) {
					builder.contentMD5(contentMd5);
				}
			}, RequestBody.fromBytes(bytes));
		}
		catch (RuntimeException failure) {
			throw MediaPrimaryStorageException.classify(failure);
		}
	}

	/** Le o corpo (o proxy ja recebeu o arquivo em memoria/arquivo temporario) e devolve os bytes exatos. */
	private static byte[] bodyBytes(InputStream body) {
		try {
			return body.readAllBytes();
		}
		catch (IOException failure) {
			throw new MediaPrimaryStorageException(MediaPrimaryStorageException.Kind.OTHER,
				"Nao foi possivel ler o corpo da midia: " + failure.getClass().getSimpleName(), failure);
		}
	}

	private static String md5Base64(byte[] bytes) {
		try {
			return java.util.Base64.getEncoder().encodeToString(MessageDigest.getInstance("MD5").digest(bytes));
		}
		catch (NoSuchAlgorithmException impossible) {
			return null;
		}
	}
}