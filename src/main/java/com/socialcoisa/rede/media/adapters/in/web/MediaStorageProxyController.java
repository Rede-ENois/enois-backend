package com.socialcoisa.rede.media.adapters.in.web;

import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import com.socialcoisa.rede.media.application.port.out.MediaAssetRepository;
import com.socialcoisa.rede.media.application.port.out.MediaObjectStore;
import com.socialcoisa.rede.media.domain.MediaAsset;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/**
 * A mídia passa pelo nosso host, em vez de o navegador falar com o bucket.
 *
 * <p>O gateway S3 do b7cloud não implementa CORS (`PutBucketCors` responde `InternalError`) e o
 * bucket não é público: o `PUT` assinado direto no bucket morre no preflight e nenhuma imagem
 * abre. Servindo `/api/storage/{chave}` daqui, o navegador fica na mesma origem da API e o pod
 * fala com o bucket usando a credencial que já tem.</p>
 *
 * <p>O caminho é o mesmo `objectKey` gravado no asset, então as URLs antigas só precisam de troca
 * de prefixo — nada de remapear objeto.</p>
 */
@RestController
@RequestMapping("/storage")
class MediaStorageProxyController {

	private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(MediaStorageProxyController.class);

	/** Vazio quando o storage e o ImageKit (nao ha bucket para servir). */
	private final ObjectProvider<MediaObjectStore> storeProvider;
	/** A frente do storage para imagem/video pequeno: o bucket leva segundos por arquivo. */
	private final com.socialcoisa.rede.media.application.MediaLeituraEmCache leituras;
	private final MediaAssetRepository assets;
	private final CurrentUserResolver currentUserResolver;
	private final com.socialcoisa.rede.media.application.MediaMetadataSanitizer sanitizer;
	private final com.socialcoisa.rede.media.application.MediaImageModerationService imageModeration;
	private final com.socialcoisa.rede.media.application.MediaDimensionsService dimensions;
	/** Opcional: sem registry (testes que montam o controller na mao) nada e registrado. */
	private final ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meters;
	private final com.socialcoisa.rede.media.application.MediaUploadStageMetrics stageMetrics;
	/** PDF não passa pelo classificador de imagem; as páginas dele passam, e isto as dispara. */
	private final com.socialcoisa.rede.media.application.MediaPageRenderService pageRender;
	/** Leitura do documento enquanto as páginas ainda estão em análise. */
	private final com.socialcoisa.rede.media.application.port.out.MediaPageSets pages;
	/** Gravacao com fallback publico (B7 primario -> GitHub so para imagem publica elegivel). */
	private final com.socialcoisa.rede.media.application.MediaWriteWithFallback escritas;
	/** Checagens tecnicas (assinatura, cabecalho, dimensoes) antes da moderacao e da gravacao. */
	private final com.socialcoisa.rede.media.application.MediaContentValidator contentValidator;

	MediaStorageProxyController(ObjectProvider<MediaObjectStore> storeProvider,
			com.socialcoisa.rede.media.application.MediaLeituraEmCache leituras, MediaAssetRepository assets,
			CurrentUserResolver currentUserResolver,
			com.socialcoisa.rede.media.application.MediaMetadataSanitizer sanitizer,
			com.socialcoisa.rede.media.application.MediaImageModerationService imageModeration,
			com.socialcoisa.rede.media.application.MediaDimensionsService dimensions,
			ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meters,
			com.socialcoisa.rede.media.application.MediaUploadStageMetrics stageMetrics,
			com.socialcoisa.rede.media.application.MediaPageRenderService pageRender,
			com.socialcoisa.rede.media.application.port.out.MediaPageSets pages,
			com.socialcoisa.rede.media.application.MediaWriteWithFallback escritas,
			com.socialcoisa.rede.media.application.MediaContentValidator contentValidator) {
		this.storeProvider = storeProvider;
		this.leituras = leituras;
		this.assets = assets;
		this.currentUserResolver = currentUserResolver;
		this.sanitizer = sanitizer;
		this.imageModeration = imageModeration;
		this.dimensions = dimensions;
		this.meters = meters;
		this.stageMetrics = stageMetrics;
		this.pageRender = pageRender;
		this.pages = pages;
		this.escritas = escritas;
		this.contentValidator = contentValidator;
	}

	private MediaObjectStore store() {
		MediaObjectStore store = storeProvider.getIfAvailable();
		if (store == null) {
			throw new ApiException(503, "MEDIA_STORAGE_DISABLED", "Armazenamento de midia indisponivel.");
		}
		return store;
	}

	/**
	 * Leitura publica, como o `GET /media/{id}`: a chave so aparece em conteudo que qualquer
	 * pessoa ja pode ver, e `<img src>` nao manda `Origin` — exigir sessao aqui deixaria o post
	 * sem imagem para quem nao entrou.
	 *
	 * <p>Sem migracao oportunista: a leitura e streaming direto do storage ativo. Objetos antigos
	 * gravados no ImageKit continuam servidos pelas URLs dele gravadas no banco; objetos novos
	 * nascem no S3 ja limpos (a sanitizacao acontece na escrita). Nada de escrita dentro de
	 * leitura — era isso que causava hangs de 30-60s no primeiro acesso (25/10).</p>
	 */
	@GetMapping("/{*key}")
	ResponseEntity<StreamingResponseBody> read(@PathVariable String key,
			@RequestHeader(value = HttpHeaders.RANGE, required = false) String range,
			@RequestParam(value = "disposition", required = false) String disposition,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		String objectKey = objectKey(key);
		MediaAsset asset = assets.findById(mediaIdOf(objectKey)).orElse(null);
		boolean moderatorOnly = asset != null && com.socialcoisa.rede.media.application.MediaService
			.REPORT_CAPTURE_PURPOSE.equals(asset.purpose());
		if (moderatorOnly) {
			// A prova de denúncia não passa por aqui: ela mora em chave privada e sai pelo endereço do
			// envio (ver ReportAttachmentController). Responder 404 mantém a rota pública de mídia
			// pública — e não confirma a existência da prova a quem só sabe o id do asset.
			throw new ApiException(404, "MEDIA_NOT_FOUND", "Midia nao encontrada.");
		}
		MediaObjectStore.StoredObject object;
		try {
			// Imagem pequena sai da memoria do pod depois da primeira vez; video e o resto vao ao bucket.
			object = leituras.read(objectKey, range);
		}
		catch (RuntimeException missing) {
			throw new ApiException(404, "MEDIA_NOT_FOUND", "Midia nao encontrada.");
		}
		if (asset != null && awaitingPages(asset, sessionToken)) {
			// Documento cujas páginas ainda estão em análise: só quem enviou o vê. A leitura pública
			// dele abriria justamente o que a checagem ainda não liberou.
			throw new ApiException(404, "MEDIA_NOT_FOUND", "Midia nao encontrada.");
		}
		String mime = asset != null ? asset.mimeType() : object.contentType();
		// Only the media types the upload accepts render inline; anything else (legacy objects with an
		// unexpected type) is served as an opaque download. nosniff comes from SecurityHeadersFilter.
		// Pedir `?disposition=attachment` também força o download — o painel de denúncia mostra o
		// arquivo que a própria pessoa enviou, e o anexo não deve renderizar na origem do app.
		boolean inline = com.socialcoisa.rede.media.application.MediaService.isAllowedMimeType(mime)
			&& !moderatorOnly && !"attachment".equalsIgnoreCase(disposition);
		ResponseEntity.BodyBuilder response = ResponseEntity
			.status(object.contentRange() == null ? HttpStatus.OK : HttpStatus.PARTIAL_CONTENT)
			.header(HttpHeaders.CONTENT_TYPE, inline ? mime : "application/octet-stream")
			.header(HttpHeaders.CONTENT_DISPOSITION, inline ? "inline" : "attachment")
			.header(HttpHeaders.ACCEPT_RANGES, "bytes")
			.contentLength(object.length())
			// A chave tem uuid: o conteúdo daquele endereço nunca muda, então pode ficar em cache.
			// A captura de denúncia é a exceção: prova de moderação não fica em cache público.
			.header(HttpHeaders.CACHE_CONTROL, moderatorOnly ? "private, no-store"
				: "public, max-age=31536000, immutable");
		if (inline && "image/svg+xml".equalsIgnoreCase(mime)) {
			response.header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; sandbox");
		}
		if (object.contentRange() != null) {
			response.header(HttpHeaders.CONTENT_RANGE, object.contentRange());
		}
		if (object.eTag() != null) {
			response.eTag(object.eTag());
		}
		return response.body(output -> {
			try (var body = object.body()) {
				body.transferTo(output);
			}
		});
	}

	/**
	 * PDF com página ainda sem veredito, lido por outra pessoa: responder 404 mantém a rota pública e
	 * não confirma o conteúdo a quem só sabe a chave. Quem enviou continua lendo o próprio arquivo —
	 * a tela ainda mostra o documento no post, e é justamente a prévia que a pessoa precisa ver para
	 * conferir se o arquivo saiu certo.
	 *
	 * <p>Sem sessão (ou com sessão que não é do dono) a leitura continua 404 — é o que mantém a
	 * rota pública sem confirmar conteúdo a quem só sabe a chave.</p>
	 */
	private boolean awaitingPages(MediaAsset asset, String sessionToken) {
		if (asset.mimeType() == null || !"application/pdf".equals(asset.mimeType())) {
			return false;
		}
		if (sessionToken != null) {
			try {
				if (asset.ownerId().value().equals(currentUserResolver.resolve(sessionToken).id().value())) {
					return false;
				}
			}
			catch (RuntimeException semSessao) {
				// Sessão inválida segue como anônima: só o 404 mantém a rota pública.
			}
		}
		return !pages.uncheckedOf(asset.id()).isEmpty();
	}

	/**
	 * Subida pelo app (o navegador nao consegue PUT no bucket). A autorizacao e a sessao do dono
	 * do asset, e a chave precisa bater exatamente com a que foi registrada para ele — assim esta
	 * rota nao vira um "escreva em qualquer lugar do bucket".
	 */
	@PutMapping("/{*key}")
	ResponseEntity<Map<String, String>> write(@PathVariable String key,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = HttpHeaders.CONTENT_TYPE, required = false) String contentType,
			HttpServletRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String objectKey = objectKey(key);
		MediaAsset asset = assets.findById(mediaIdOf(objectKey))
			.orElseThrow(() -> new ApiException(404, "MEDIA_NOT_FOUND", "Midia nao encontrada."));
		if (!asset.ownerId().value().equals(user.id().value())) {
			throw new ApiException(403, "MEDIA_FORBIDDEN", "Esta midia nao e sua.");
		}
		// Subida sempre pela chave exata do asset. Para a prova de denúncia, essa chave é a privada:
		// é para lá que o objeto vai, e é de lá que a rota assinada o lê.
		if (!asset.objectKey().equals(objectKey)) {
			throw new ApiException(400, "MEDIA_KEY_MISMATCH", "Chave de midia invalida.");
		}
		// Figurinha tem rota própria, que confere assinatura/dimensões/integridade antes de gravar.
		// A subida genérica limpa metadados mas não confere o arquivo: por aqui passaria um poliglota.
		if (com.socialcoisa.rede.media.application.MediaService.FIGURINHA_PURPOSE.equals(asset.purpose())) {
			throw new ApiException(409, "MEDIA_USE_FIGURINHA_UPLOAD",
				"Figurinhas são enviadas pelo cadastro de figurinhas.");
		}
		long length = request.getContentLengthLong();
		if (length <= 0) {
			throw new ApiException(411, "MEDIA_LENGTH_REQUIRED", "Informe o tamanho do arquivo.");
		}
		// O tamanho declarado em POST /media/uploads e o contrato do upload. Sem esta comparacao,
		// um asset de 68 bytes aceitava um corpo de centenas de MB e ficava servido publicamente.
		if (length != asset.size()) {
			throw new ApiException(400, "MEDIA_SIZE_MISMATCH",
				"O tamanho enviado nao corresponde ao declarado no upload.");
		}
		String mime = asset.mimeType();
		long startedAt = System.nanoTime();
		try {
			if (length > com.socialcoisa.rede.media.application.MediaMetadataSanitizer.MAX_IN_MEMORY) {
				if (sanitizer.supportsInMemory(mime)) {
					stageMetrics.record("sanitize", com.socialcoisa.rede.media.application.MediaUploadStageMetrics.Outcome.BLOCKED, startedAt);
					throw new ApiException(413, "MEDIA_TOO_LARGE",
						"Arquivo grande demais para a limpeza de metadados.");
				}
				// Vídeo/áudio grande: arquivo temporário + ffmpeg, sem carregar tudo em memória.
				long sanitizeStartedAt = System.nanoTime();
				java.nio.file.Path sanitized;
				try {
					sanitized = sanitizer.sanitizeToFile(request.getInputStream(), mime, objectKey);
				}
				catch (java.io.IOException failure) {
					stageMetrics.record("sanitize", com.socialcoisa.rede.media.application.MediaUploadStageMetrics.Outcome.ERROR, sanitizeStartedAt);
					throw failure;
				}
				stageMetrics.record("sanitize", com.socialcoisa.rede.media.application.MediaUploadStageMetrics.Outcome.OK, sanitizeStartedAt);
				try {
					// Video/audio/PDF nao vao para o fallback publico (so imagem publica): a rota segue
					// com o primario apenas, mas passa pelo mesmo ponto para o log/metrica unicos.
					writeToBucket(asset, objectKey, mime, java.nio.file.Files.size(sanitized),
						java.nio.file.Files.readAllBytes(sanitized), length, startedAt);
				}
				finally {
					java.nio.file.Files.deleteIfExists(sanitized);
				}
			}
			else {
				byte[] raw = request.getInputStream().readAllBytes();
				// LIMPEZA NA ESCRITA: EXIF/GPS/XMP/IPTC não chegam ao bucket.
				long sanitizeStartedAt = System.nanoTime();
				byte[] clean;
				try {
					clean = sanitizer.sanitize(raw, mime, objectKey);
				}
				catch (RuntimeException failure) {
					stageMetrics.record("sanitize", com.socialcoisa.rede.media.application.MediaUploadStageMetrics.Outcome.ERROR, sanitizeStartedAt);
					throw failure;
				}
				stageMetrics.record("sanitize", com.socialcoisa.rede.media.application.MediaUploadStageMetrics.Outcome.OK, sanitizeStartedAt);
				// Integridade tecnica (assinatura/cabecalho/dimensoes) antes de qualquer classificacao.
				contentValidator.validate(clean, mime);
				// A captura de denúncia mostra a própria violação (é a prova): a checagem de imagem
				// pública recusaria o arquivo. Ela não é publicada — mora em chave privada e sai só
				// pelo endereço assinado do envio (ReportAttachmentController).
				if (!com.socialcoisa.rede.media.application.MediaService.REPORT_CAPTURE_PURPOSE
					.equals(asset.purpose())) {
					imageModeration.verifyBeforeStorage(clean, mime);
				}
				writeToBucket(asset, objectKey, mime, clean.length, clean, length, startedAt);
				dimensions.recordUploaded(asset, clean);
			}
			// O classificador de imagem não lê PDF: o arquivo passa inteiro e o que está desenhado nas
			// folhas nunca é olhado. Cada página é desenhada, checada e só então gravada — fora da
			// resposta, para não segurar o envio. O tipo já é o do asset, então para não-PDF não faz nada.
			//
			// O asset é relido: o pedido de páginas pode já ter marcado a remoção deste PDF (e um asset
			// relido de versão antiga apagaria essa marca na próxima gravação).
			// A checagem das páginas é o que as libera — e ela custa download e modelo. Roda na mesma
			// tarefa, depois do render: a análise de um PDF nunca começa antes das páginas existirem.
			pageRender.renderLater(assets.findById(asset.id()).orElse(asset));
		}
		catch (com.socialcoisa.rede.media.application.MediaTemporaryFiles.UnavailableException failure) {
			// Disco do pod recusando o temporario do video grande: nao e erro do arquivo que a pessoa
			// enviou, e a mensagem nao pode expor o caminho interno.
			LOG.error("media_upload_temp_unavailable mime={} receivedBytes={} cause={}", mime, length,
				failure.getClass().getName());
			throw new ApiException(503, "MEDIA_UPLOAD_UNAVAILABLE",
				"Nao foi possivel processar o arquivo agora. Tente novamente em instantes.", failure);
		}
		catch (java.io.IOException failure) {
			throw new ApiException(400, "MEDIA_UPLOAD_FAILED", "Nao foi possivel ler o arquivo enviado.");
		}
		return ResponseEntity.ok(Map.of("status", "STORED", "objectKey", objectKey));
	}

	/**
	 * Grava no storage. Falha da B7 sem fallback elegivel vira 502 {@code MEDIA_STORAGE_WRITE_FAILED}
	 * com a causa anexada (log e monitoramento 5xx mostram a causa real; a mensagem ao usuario nao
	 * expoe infraestrutura). Imagem publica com falha OPERACIONAL da B7 (timeout, conexao, 5xx)
	 * cai para o GitHub publico [[MediaWriteWithFallback]]; validacao, arquivo invalido, objeto
	 * privado e erro de negocio NUNCA viram tentativa no GitHub.
	 */
	private void writeToBucket(MediaAsset asset, String objectKey, String mime, long storedBytes, byte[] body,
			long receivedBytes, long startedAt) {
		long writeStartedAt = System.nanoTime();
		try {
			escritas.write(asset, objectKey, mime, storedBytes, body);
			stageMetrics.record("write", com.socialcoisa.rede.media.application.MediaUploadStageMetrics.Outcome.OK, writeStartedAt);
			recordStoredSize(mime, storedBytes, receivedBytes, startedAt);
		}
		catch (ApiException failure) {
			stageMetrics.record("write", com.socialcoisa.rede.media.application.MediaUploadStageMetrics.Outcome.ERROR, writeStartedAt);
			throw failure;
		}
		catch (RuntimeException failure) {
			stageMetrics.record("write", com.socialcoisa.rede.media.application.MediaUploadStageMetrics.Outcome.ERROR, writeStartedAt);
			LOG.error("media_storage_write_failed mime={} receivedBytes={} storedBytes={} elapsedMs={} cause={}",
				mime, receivedBytes, storedBytes, (System.nanoTime() - startedAt) / 1_000_000L,
				failure.getClass().getName());
			throw new ApiException(502, "MEDIA_STORAGE_WRITE_FAILED",
				"Nao foi possivel gravar a midia agora. Tente novamente em instantes.", failure);
		}
	}

	/**
	 * O tamanho EFETIVO gravado, por tipo de midia. Sem compressao hoje o valor e o proprio arquivo
	 * recebido (issue #546); a serie existe para mostrar o crescimento antes de decidir se comprime,
	 * e para a diferença entre recebido e gravado aparecer quando uma compressão for adicionada.
	 * So observa: nao muda resposta, arquivo nem fluxo.
	 */
	private void recordStoredSize(String mime, long storedBytes, long receivedBytes, long startedAt) {
		String kind = mime != null && mime.contains("/") ? mime.substring(0, mime.indexOf('/')) : "unknown";
		LOG.info("media_upload_stored mime={} kind={} receivedBytes={} storedBytes={} elapsedMs={}", mime, kind,
			receivedBytes, storedBytes, (System.nanoTime() - startedAt) / 1_000_000L);
		var registry = meters.getIfAvailable();
		if (registry == null) {
			return;
		}
		// Cardinalidade fixa: o tipo (image/video/audio) e o resultado; sem tag por mimetype nem id.
		io.micrometer.core.instrument.DistributionSummary
			.builder("rede_media_upload_bytes")
			.tag("kind", kind)
			.description("Tamanho efetivo gravado por upload de midia")
			.publishPercentiles(0.5, 0.95)
			.register(registry)
			.record(storedBytes);
	}

	/** O `{*key}` chega com a barra inicial; devolvemos o caminho relativo ao bucket. */
	private static String objectKey(String key) {
		String objectKey = key == null ? "" : key.replaceAll("^/+", "");
		if (objectKey.isBlank() || objectKey.contains("..")) {
			throw new ApiException(400, "MEDIA_INVALID_KEY", "Chave de midia invalida.");
		}
		return objectKey;
	}

	/** `uploads/media_<id>/media/<uuid>/arquivo` — o prefixo do bucket pode ou não ter `uploads/`. */
	private static String mediaIdOf(String objectKey) {
		for (String part : objectKey.split("/")) {
			if (part.startsWith("media_")) {
				return part;
			}
		}
		throw new ApiException(400, "MEDIA_INVALID_KEY", "Chave de midia invalida.");
	}
}
