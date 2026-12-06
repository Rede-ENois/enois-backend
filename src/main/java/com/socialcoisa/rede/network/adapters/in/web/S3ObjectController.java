package com.socialcoisa.rede.network.adapters.in.web;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import com.socialcoisa.rede.network.application.SigV4Verifier;
import com.socialcoisa.rede.network.application.StorageCatalogService;
import com.socialcoisa.rede.network.application.StorageContentService;
import com.socialcoisa.rede.network.application.port.out.S3CredentialRepository;
import com.socialcoisa.rede.network.application.port.out.StorageCatalogRepository;
import com.socialcoisa.rede.network.domain.S3Credential;
import com.socialcoisa.rede.network.domain.StorageObject;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.COPY_SOURCE;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.PREFIX;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.checksumDeclarado;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.clientHeaders;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.comVocabularioDoS3;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.exigirMd5Conferido;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.keyOf;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.md5Declarado;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.noVocabularioDoS3;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.query;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.recusarClasseDeArmazenamentoNaoImplementada;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.recusarLeituraDeSubrecurso;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.recusarMetadadoDeObjetoNaoGuardado;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.recusarSseNaoAplicavel;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.recusarSubrecurso;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.recusarSubrecursoNaoApagavel;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.s3Error;

/**
 * As operações de <b>objeto</b> do gateway S3: {@code PUT}/{@code GET}/{@code HEAD}/{@code DELETE}
 * da chave, a cópia no servidor ({@code CopyObject}), a URL pré-assinada e o {@code OPTIONS}.
 *
 * <p>O contrato completo e as diferenças semânticas estão na doc {@code 18-storage-gateway-s3.md};
 * esta classe é o despacho do MVC. A divisão com os vizinhos:</p>
 *
 * <ul>
 *   <li>{@link S3BucketController} — criar, apagar, listar bucket e a listagem de objetos;</li>
 *   <li>{@link S3VersionController} — {@code ?versioning}, {@code ?versions}, {@code ?lifecycle};</li>
 *   <li>{@link S3MultipartController} — o upload em partes;</li>
 *   <li>{@link S3ObjectController} — este.</li>
 * </ul>
 *
 * <p><b>Documento em XML:</b> o gateway serializa à mão, com {@link S3Xml}, sem JAXB. O motivo é
 * controle de namespace e de ordem dos elementos: um JAXB muda a ordem e o SDK não protesta, mas
 * recebe um documento diferente do que a S3 manda.</p>
 */
@RestController
@RequestMapping("/s3")
class S3ObjectController {

	/** O formato de data do SigV4, usado na URL pré-assinada. */
	private static final java.time.format.DateTimeFormatter AMZ_DATE = java.time.format.DateTimeFormatter
		.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(java.time.ZoneOffset.UTC);

	private final S3CredentialRepository credentials;
	private final StorageCatalogRepository catalog;
	private final StorageCatalogService storage;
	private final StorageContentService content;
	private final S3GatewayAuth auth;
	private final S3ObjectCopy copia;
	private final CurrentUserResolver currentUserResolver;
	private final java.time.Clock clock;

	S3ObjectController(S3CredentialRepository credentials, StorageCatalogRepository catalog,
			StorageCatalogService storage, StorageContentService content, S3GatewayAuthBean authBean,
			S3ObjectCopyBean copiaBean, CurrentUserResolver currentUserResolver, java.time.Clock clock) {
		this.credentials = credentials;
		this.catalog = catalog;
		this.storage = storage;
		this.content = content;
		this.auth = authBean.gatewayAuth();
		this.copia = copiaBean.copia();
		this.currentUserResolver = currentUserResolver;
		this.clock = clock;
	}

	/**
	 * PutObject: o corpo entra pelo caminho do catálogo; a resposta devolve o ETag (o digest).
	 *
	 * <p><b>Duas fases, porque o Storage não tem tabela de buckets.</b> O nome do bucket nasce do
	 * primeiro objeto, então a donagem não pode ser conferida antes da gravação: um bucket novo ainda não
	 * tem dono, e recusar antes faria o primeiro objeto de <b>toda</b> conta falhar. A ordem é:</p>
	 * <ol>
	 *   <li>grava — a gravação é o que dá dono ao bucket;</li>
	 *   <li>pergunta — todo objeto vivo no bucket é do dono da credencial? Se um só for de outra conta, o
	 *   bucket é alheio: a gravação é desfeita e a resposta é 403.</li>
	 * </ol>
	 *
	 * <p>A desfeita nunca é lápide: {@code state = 'DELETED'} sai do {@code bucketsOf}, então apagar por
	 * cima do último objeto de uma conta faria o bucket deixar de ser dela. {@link #desfazer} remove o que
	 * esta gravação criou e devolve o objeto que ela substituiu ao estado em que estava.</p>
	 */
	@RequestMapping(value = "/{bucket}/{*key}", method = RequestMethod.PUT)
	ResponseEntity<?> putObject(@PathVariable String bucket, HttpServletRequest request) throws IOException {
		S3Credential credential = auth.authenticate(request, "PUT");
		S3GatewayAuth.requireBucket(credential, bucket);
		String key = keyOf(request);
		// Subrecurso que este gateway não implementa NÃO é PutObject: recusa antes de tocar no
		// catálogo e antes do desvio para a cópia. Ver `recusarSubrecurso`.
		recusarSubrecurso(request, "/" + bucket + "/" + key);
		// A chave apagada por outra conta é recusa antes de abrir: a lápide é tomada de posse (§4.22).
		recusarChaveDeOutraConta(credential, bucket, key);
		// SSE pedido e não aplicado é sucesso falso: recusa antes de abrir, no PUT e na cópia (§4.48).
		recusarSseNaoAplicavel(request);
		// Classe além de STANDARD é recusa antes de abrir, no PUT e na cópia (§4.49).
		recusarClasseDeArmazenamentoNaoImplementada(request);
		// Metadado que o catálogo não guarda é recusa antes de abrir, no PUT e na cópia (§4.51).
		recusarMetadadoDeObjetoNaoGuardado(request);
		String origemDaCopia = request.getHeader(COPY_SOURCE);
		if (origemDaCopia != null && !origemDaCopia.isBlank()) {
			return copia.copiar(credential, bucket, key, origemDaCopia, request);
		}
		// O tipo é o que o SDK manda; sem ele, o mesmo padrão do resto do módulo.
		String contentType = request.getContentType();
		// Refazer um PUT na mesma chave é o caso normal do S3: `beginUpload` devolve o objeto que já
		// existe, que pode estar STORED. Guardar o estado de antes é o que permite devolvê-lo intacto
		// se a gravação for recusada por donagem (§4.22).
		StorageObject antes = catalog.find(bucket, key).orElse(null);
		// `If-None-Match`/`If-Match` no PUT: o cliente pediu uma CONDIÇÃO, e a resposta de "a chave
		// existe" é `412 PreconditionFailed`, não `409 ObjectAlreadyStored` (que é a confissão de que
		// o gateway não sobrescreve). Antes os dois cabeçalhos eram ignorados: `--if-none-match '*'`
		// — o jeito de criar sem sobrescrever — recebia a recusa da sobrescrita ou, com o objeto
		// PENDING, gravava por cima. A conferência vem antes de abrir upload (§4.29).
		// Um `PENDING` é gravação em curso, não versão publicada: o `sha256` dele é nulo, e comparar
		// com ele faria `If-Match` do ETag confirmado anterior falhar só por haver upload na vez.
		S3ObjectDiagnostics.exigirPrecondicoesDoPut(request,
			antes != null && antes.state() == com.socialcoisa.rede.network.domain.StorageObjectState.PENDING ? null : antes);
		// `Content-MD5` e `x-amz-checksum-*`: conferidos ANTES de abrir upload (§4.44, §4.46). Um digest
		// que não bate recusa aqui, sem deixar linha aberta nem objeto PENDING atrás — por isso o corpo
		// é lido para memória quando algum cabeçalho de integridade veio (quem pede conferência já
		// aceita o custo dela).
		byte[] md5Declarado = md5Declarado(request);
		S3GatewaySupport.CheckSumDeclarado checksum = checksumDeclarado(request);
		byte[] corpoConferido = null;
		if (md5Declarado != null || checksum != null) {
			try {
				corpoConferido = S3GatewaySupport.body(request).readAllBytes();
			}
			catch (IOException falha) {
				throw s3Error(400, "InvalidRequest", "Nao foi possivel ler o corpo.");
			}
			if (md5Declarado != null) {
				exigirMd5Conferido(corpoConferido, md5Declarado);
			}
			if (checksum != null) {
				checksum.conferir(corpoConferido);
			}
		}
		// O retrato do que a linha declarava, lido antes de `saveClientHeaders` trocá-lo (§4.22).
		StorageCatalogService.ClientHeaders antesDeclarados = StorageCatalogService.ClientHeaders.NONE;
		// Metadado e cabeçalhos declarados junto do corpo (V367): lidos ANTES da gravação, porque cabeçalho
		// recusado não pode deixar objeto criado — nem um PENDING decorado com o que não foi aceito.
		StorageCatalogService.ClientHeaders declarados = clientHeaders(request);
		StorageObject pending;
		try {
			pending = storage.beginUpload(credential.ownerUserId(), bucket, key,
				contentType == null ? "application/octet-stream" : contentType);
		}
		catch (ApiException recusado) {
			// A cota também recusa aqui, e no mesmo vocabulário do S3: o SDK lê `Code`, não o JSON
			// do Control Plane. A abertura traduzia pelo `catch` da gravação, que ela nunca alcança.
			throw noVocabularioDoS3(recusado);
		}
		// O retrato de antes é a linha que o `finishUpload` vai gravar, lida <b>depois</b> da abertura e
		// <b>antes</b> do `saveClientHeaders`: `beginUpload` devolve a linha da chave — a mesma, se ela
		// ainda está viva, ou a nova que substitui a aposentada — com o conteúdo e o metadado que ela
		// tem. Se a gravação for recusada, é isto que volta.
		antes = pending;
		// O `saveClientHeaders` troca o que a linha declarava pelos desta requisição — e um `PUT` sem
		// `x-amz-meta-*` apagaria o metadado do dono. O que a linha já tinha é lido ANTES e volta na
		// recusa, junto do resto do retrato.
		antesDeclarados = storage.declaredHeaders(antes);
		storage.saveClientHeaders(pending, declarados);
		// "Criar" é a linha ainda sem corpo: a chave nova e a que uma linha anterior deixou sem conteúdo.
		// Reescrever um objeto confirmado é 409, o mesmo contrato de antes desta mudança. Numa chave nova
		// de outra conta, a recusa por donagem apaga esta linha — sem conteúdo, nada a devolver.
		boolean iaCriar = antes.bytes() == null;
		if (!iaCriar && antes.state() != com.socialcoisa.rede.network.domain.StorageObjectState.PENDING) {
			throw s3Error(409, "ObjectAlreadyStored", "A chave ja tem copia confirmada; use outro nome de chave.");
		}
		// O catálogo mede o digest em pedaços de 64 KiB e grava; é o mesmo caminho da rota do nó.
		// A recusa por cota de participante é 507 <b>no formato do S3</b> com o código interno: o SDK
		// não conhece "STORAGE_OWNER_QUOTA_EXCEEDED", e um XML sem `Code` que ele entenda viraria
		// falha opaca do cliente em vez de "seu espaço acabou".
		StorageObject stored;
		try {
			// Corpo vazio é objeto válido no S3 (marcador de "pasta" do `aws s3 cp --recursive`):
			// o caminho do cliente aceita 0 byte, o do nó continua recusando.
			stored = storage.finishUploadPermitindoVazio(pending.id(),
				corpoConferido != null ? new java.io.ByteArrayInputStream(corpoConferido) : S3GatewaySupport.body(request),
				credential.ownerUserId());
		}
		catch (ApiException recusado) {
			throw noVocabularioDoS3(recusado);
		}
		if (!auth.bucketSemDono(bucket, credential.ownerUserId())) {
			desfazer(stored, antes, antesDeclarados);
			throw s3Error(403, "AccessDenied", "Este bucket nao e do dono da credencial.");
		}
		// A requisição passou: o corpo de antes não serve mais e o backup sai do disco.
		storage.soltarBackup(stored.id());
		return ResponseEntity.ok()
			.eTag("\"" + stored.sha256() + "\"")
			.header(HttpHeaders.CONTENT_LENGTH, "0")
			.build();
	}

	/**
	 * A chave apagada por <b>outra conta</b> ainda está resolvida pela lápide dela.
	 *
	 * <p><b>Antes:</b> a recusa por donagem conferia o bucket pelo que estava visível — a lápide do
	 * dono e o objeto do intruso apareciam juntos, e a gravação do intruso passava. Na pior ordem de
	 * eventos, um {@code PUT} numa chave vizinha depois do {@code DELETE} do dono deixava a chave
	 * <b>inteira</b> com o objeto do intruso (tipo, metadado e nome de anexo dele) e respondia
	 * {@code 200}: o {@code DELETE} do dono não entregava o nome da chave.</p>
	 *
	 * <p><b>Agora:</b> a lápide é uma tomada de posse — a chave só volta a aceitar escrita de quem
	 * a apagou. É a regra do bucket aplicada à chave, e a resposta continua no vocabulário do S3
	 * ({@code 403 AccessDenied}).</p>
	 */
	private void recusarChaveDeOutraConta(S3Credential credential, String bucket, String key) {
		catalog.find(bucket, key).ifPresent(atual -> {
			if (atual.state() == com.socialcoisa.rede.network.domain.StorageObjectState.DELETED
					&& !credential.ownerUserId().equals(atual.createdBy())) {
				throw s3Error(403, "AccessDenied", "A chave foi removida por outra conta.");
			}
		});
	}

	/**
	 * Desfaz uma gravação recusada por donagem.
	 *
	 * <p>O que conta é <b>a linha desta gravação</b>, não {@code stored.id()}: quando a chave já existia,
	 * {@code finishUpload} devolve o <i>mesmo</i> id, e apagar a linha seria apagar o objeto do dono — o
	 * oposto do que a recusa quer. Por isso só a linha que ainda não tinha corpo é removida; o que
	 * existia antes volta inteiro — estado, conteúdo, tipo, metadado e prazo —, e o corpo já gravado
	 * pelo {@code finishUpload} é trocado pelos bytes de antes.</p>
	 */
	private void desfazer(StorageObject stored, StorageObject antes,
			StorageCatalogService.ClientHeaders antesDeclarados) {
		if (antes.bytes() != null || antes.state() != com.socialcoisa.rede.network.domain.StorageObjectState.PENDING) {
			// A chave já tinha objeto: o que a recusa devolve é o retrato de antes — estado, conteúdo,
			// tipo, metadado e prazo —, porque o `finishUpload` deixou ali o da gravação recusada.
			// Apagar a linha seria apagar o objeto do dono.
			// Pelo serviço, não pelo repositório: é ele que guarda o corpo de antes e o devolve ao
			// disco. Só os metadados, o HEAD reportava o retrato do dono e o GET servia os bytes da
			// gravação recusada.
			storage.restorePending(stored.id(), antes.contentType(), antes.bytes(), antes.sha256(),
				antesDeclarados.metadata(), antesDeclarados.cacheControl(), antesDeclarados.contentDisposition(),
				antes.expiresAt());
			return;
		}
		// A linha era desta gravação — sem conteúdo e sem estado. Apagá-la é o que impede o objeto
		// recusado de dar o bucket ao intruso.
		catalog.discardPending(stored.id());
	}

	/**
	 * GetObject: Range/206/416, 304 por If-None-Match ou If-Modified-Since, ETag = digest.
	 *
	 * <p><b>Ordem deliberada:</b> donagem antes da existência. O S3 responde 404 a um bucket que o
	 * chamador não pode ver; aqui a resposta é 403. O motivo é que um 404 para quem tem credencial válida
	 * deixaria o chamador achar que o bucket é dele e o objeto sumiu — e o Storage não tem "bucket
	 * privado": ou é do dono, ou não existe para ele.</p>
	 */
	@GetMapping("/{bucket}/{*key}")
	ResponseEntity<StreamingResponseBody> getObject(@PathVariable String bucket, HttpServletRequest request)
		throws IOException {
		S3Credential credential = auth.authenticate(request, "GET");
		S3GatewayAuth.requireBucket(credential, bucket);
		auth.requireBucketDoDono(credential, bucket);
		// `GET ?acl` é a leitura da ACL do objeto, não do objeto: sem esta recusa, a rota servia o
		// arquivo em 200, e o cliente lia "a ACL é o conteúdo do arquivo". Mesma lista do PUT.
		recusarSubrecurso(request, "/" + bucket + "/" + keyOf(request));
		recusarLeituraDeSubrecurso(request, "/" + bucket + "/" + keyOf(request));
		// `If-Match` é a pré-condição do download condicional (§4.63), como no S3.
		StorageObject object = objetoPedido(credential, bucket, keyOf(request), request, "GET");
		return comVocabularioDoS3(() -> content.respond(object, request.getHeader(HttpHeaders.RANGE),
			request.getHeader(HttpHeaders.IF_NONE_MATCH), request.getHeader(HttpHeaders.IF_MODIFIED_SINCE),
			request.getHeader("If-Range"), request.getHeader(HttpHeaders.IF_MATCH)));
	}

	/** HeadObject: mesmos cabeçalhos do GetObject, sem corpo. */
	@RequestMapping(value = "/{bucket}/{*key}", method = RequestMethod.HEAD)
	ResponseEntity<StreamingResponseBody> headObject(@PathVariable String bucket, HttpServletRequest request)
			throws IOException {
		S3Credential credential = auth.authenticate(request, "GET");
		S3GatewayAuth.requireBucket(credential, bucket);
		auth.requireBucketDoDono(credential, bucket);
		// O `HEAD` e o `GET` sem corpo: a mesma pergunta tem a mesma recusa — as duas listas, não só a
		// dos subrecursos de leitura. Sem a primeira, `HEAD ?acl` respondia 200 com o tamanho e o tipo
		// do arquivo, que é a pergunta errada com cara de certa (§4.41).
		recusarSubrecurso(request, "/" + bucket + "/" + keyOf(request));
		recusarLeituraDeSubrecurso(request, "/" + bucket + "/" + keyOf(request));
		StorageObject object = objetoPedido(credential, bucket, keyOf(request), request, "HEAD");
		return comVocabularioDoS3(() -> content.head(object, request.getHeader(HttpHeaders.IF_NONE_MATCH),
			request.getHeader(HttpHeaders.IF_MODIFIED_SINCE), request.getHeader(HttpHeaders.IF_MATCH)));
	}

	/** DeleteObject: lápide no catálogo. A resposta é 204 mesmo se a chave não existir (igual ao S3). */
	@DeleteMapping("/{bucket}/{*key}")
	ResponseEntity<Void> deleteObject(@PathVariable String bucket, HttpServletRequest request) {
		S3Credential credential = auth.authenticate(request, "DELETE");
		S3GatewayAuth.requireBucket(credential, bucket);
		auth.requireBucketDoDono(credential, bucket);
		String key = keyOf(request);
		// O DELETE não olhava a consulta: `?versionId=1` apagava a chave inteira, e `?tagging`/`?acl`
		// respondiam 204 com o objeto apagado em vez de mexer no subrecurso (§4.45).
		recusarSubrecursoNaoApagavel(request, "/" + bucket + "/" + key);
		Optional<StorageObject> object = catalog.find(bucket, key);
		if (object.isPresent()) {
			storage.delete(credential.ownerUserId(), bucket, key);
		}
		return ResponseEntity.noContent().build();
	}

	/**
	 * O objeto que o pedido nomeia: a versão do {@code ?versionId=}, ou a corrente (§4.68).
	 *
	 * <p><b>Antes:</b> {@code ?versionId=} respondia {@code 501 NotImplemented} — o subrecurso estava
	 * na lista de leituras não endereçadas, por não haver como servir outra versão. Mas o gateway
	 * <b>guarda</b> o histórico: com {@code ?versioning Enabled} a versão substituída fica
	 * {@code STORED} e servível, e o {@code ListObjectVersions} a lista com {@code <VersionId>}.
	 * Recusar a leitura de uma versão que está gravada é negar o dado que se tem, e o cliente que
	 * lista o histórico não consegue usá-lo — nem para restaurar, que abre a origem.</p>
	 *
	 * <p><b>Agora:</b> {@code versionId} numérico resolve aquela versão; {@code NoSuchVersion} para
	 * versão que não existe (ou cujo conteúdo foi removido), e {@code 400 InvalidArgument} para valor
	 * que não é número — a mesma régua do marcador do {@code ListObjectVersions}. Sem
	 * {@code versionId}, a corrente.</p>
	 *
	 * <p><b>Dono:</b> a versão é do dono da credencial, como todo objeto no gateway. O
	 * {@code requireBucketDoDono} passa com qualquer objeto meu no bucket, e o histórico da chave
	 * guarda linhas de outras contas (é o estado que o {@code ListObjectVersions} filtra); sem esta
	 * conferência, a versão <b>substituída</b> alheia — justamente a que o {@code GET} corrente não
	 * expõe — seria servida por {@code ?versionId=}. A resposta é {@code 403 AccessDenied}, a mesma do
	 * {@code DELETE} e do {@code CopyObject}, e não revela que a chave existe.</p>
	 */
	StorageObject objetoPedido(S3Credential credential, String bucket, String chave,
			HttpServletRequest request, String operacao) {
		String versionId = query(request).get("versionId");
		StorageObject object;
		if (versionId == null || versionId.isBlank()) {
			object = comVocabularioDoS3(() -> storage.requireDownloadable(bucket, chave, operacao));
		}
		else {
			long versao;
			try {
				versao = Long.parseLong(versionId.trim());
			}
			catch (NumberFormatException naoEhNumero) {
				throw s3Error(400, "InvalidArgument",
					"O versionId tem de ser o numero da versao que o ListObjectVersions emitiu.");
			}
			final long pedida = versao;
			object = comVocabularioDoS3(() -> storage.requireVersion(bucket, chave, pedida, operacao));
		}
		if (!credential.ownerUserId().equals(object.createdBy())) {
			throw s3Error(403, "AccessDenied", "O objeto nao e do dono da credencial.");
		}
		return object;
	}

	/**
	 * O {@code OPTIONS} do gateway: as operações que **esta** credencial e **esta** chave deixam
	 * fazer (§4.62). Chamado pelo {@link S3OptionsFilter}, que intercepta antes do
	 * {@code DispatcherServlet} — ele responderia {@code OPTIONS} sozinho, com o {@code Allow} dos
	 * métodos mapeados (inclusive os que nenhuma rota atende).
	 *
	 * <p><b>Antes:</b> o preflight de CORS do Control Plane respondia todo {@code OPTIONS} antes de
	 * qualquer autenticação, com o {@code Allow} do servidor
	 * (<code>PUT,GET,HEAD,DELETE,POST,OPTIONS</code>): uma credencial só de leitura ouvia que podia
	 * apagar, e quem não se identificou ouvia a mesma lista.</p>
	 *
	 * <p><b>Agora:</b> o {@code OPTIONS} passa pela SigV4 como qualquer verbo. Sem assinatura é
	 * {@code 403} em XML; com assinatura, {@code 200} e um {@code Allow} montado das operações da
	 * credencial. A chave precisa existir e ser do dono da credencial — o gateway não diz, nem a
	 * quem tem credencial válida, que uma chave que não é sua está lá.</p>
	 */
	void responderOptions(HttpServletRequest request, HttpServletResponse response) throws IOException {
		String caminho = request.getRequestURI().substring(request.getContextPath().length());
		String[] partes = caminho.length() > PREFIX.length() + 1
			? caminho.substring(PREFIX.length() + 1).split("/", 2) : new String[0];
		if (partes.length == 0 || partes[0].isBlank()) {
			// `/s3` e `/s3/`: a pergunta é sobre a instalação, e a assinatura já basta.
			S3Credential credencial = auth.authenticate(request, "GET");
			escreverAllow(response, allowDe(credencial));
			return;
		}
		String bucket = partes[0];
		S3Credential credential = auth.authenticate(request, "GET");
		S3GatewayAuth.requireBucket(credential, bucket);
		auth.requireBucketDoDono(credential, bucket);
		if (partes.length > 1) {
			// A chave que não existe não ganha lista de métodos: `OPTIONS` de chave fantasma é o
			// `404 NoSuchKey` do `HEAD`, não o `403` do bucket (§4.62).
			String chave = partes[1];
			comVocabularioDoS3(() -> storage.requireDownloadable(bucket, chave, "OPTIONS"));
		}
		escreverAllow(response, allowDe(credential));
	}

	/** O {@code Allow} desta credencial: exatamente o que ela pode fazer aqui, mais {@code OPTIONS}. */
	private static String allowDe(S3Credential credential) {
		java.util.List<String> verbos = new java.util.ArrayList<>();
		if (credential.allows("GET")) {
			verbos.addAll(java.util.List.of("GET", "HEAD"));
		}
		if (credential.allows("PUT")) {
			verbos.add("PUT");
		}
		if (credential.allows("DELETE")) {
			verbos.add("DELETE");
		}
		verbos.add("OPTIONS");
		return String.join(", ", verbos);
	}

	private static void escreverAllow(HttpServletResponse response, String allow) throws IOException {
		response.setStatus(200);
		response.setHeader(HttpHeaders.ALLOW, allow);
	}

	/**
	 * Emite uma URL pré-assinada ({@code POST /s3/{bucket}/presign?key=fotos%2Fgato.jpg}).
	 *
	 * <p>A chave vem em parâmetro, e não no caminho: o caminho de objeto do gateway é
	 * {@code /{bucket}/{*key}}, um segmento que engole o resto — uma rota {@code /{bucket}/{*key}/presigned}
	 * colide com ele no mesmo verbo {@code POST} e o MVC não consegue escolher entre as duas. Como a
	 * chave já vai codificada na URL emitida, pedi-la em parâmetro custa uma codificação a quem emite.</p>
	 *
	 * <p>Quem emite é quem tem o segredo — o Control Plane, autenticado pela sessão do dono, não por
	 * credencial S3. A URL carrega {@code X-Amz-Signature} e vale até expirar; a credencial nunca sai
	 * daqui, que é o motivo de a URL existir (o navegador recebe uma URL curta, não uma chave).</p>
	 *
	 * <p><b>Verbo:</b> só {@code GET} e {@code PUT}. {@code DELETE} por URL é o mesmo que dar a lápide
	 * a qualquer portador de um link vazado, e {@code LIST} por URL vaza a listagem do bucket para quem
	 * recebia um objeto só.</p>
	 */
	@PostMapping("/{bucket}/presign")
	Map<String, Object> presign(@PathVariable String bucket,
			@RequestParam(required = false) String key,
			@RequestParam(defaultValue = "GET") String method,
			@RequestParam(defaultValue = "900") long expires,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			HttpServletRequest request) {
		// Sessão primeiro, parâmetro depois: a rota vive sob `/s3` e responde no vocabulário de erro do
		// S3. Recusar pelo parâmetro ausente antes da autenticação diria a quem não está logado qual é
		// a forma da chamada e devolveria 400 em vez do 403 do protocolo.
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		if (key == null || key.isBlank()) {
			throw s3Error(400, "InvalidArgument", "Informe a chave do objeto.");
		}
		String verbo = method.toUpperCase(java.util.Locale.ROOT);
		if (!"GET".equals(verbo) && !"PUT".equals(verbo)) {
			throw s3Error(400, "InvalidArgument", "URL pre-assinada so para GET ou PUT.");
		}
		if (expires <= 0 || expires > SigV4Verifier.MAX_PRESIGNED_SECONDS) {
			throw s3Error(400, "InvalidArgument",
				"Expira em segundos entre 1 e " + SigV4Verifier.MAX_PRESIGNED_SECONDS + ".");
		}
		// O bucket tem de ser DESTE dono. Não basta o escopo da credencial: `allowedBucket == null`
		// significa "todos os buckets do dono", não "todos os buckets da rede" — e uma URL emitida
		// sai das mãos do dono, então o escopo ilimitado não pode virar um link para o bucket de
		// outra pessoa. A lista de buckets do dono já existe no catálogo (a mesma do ListBuckets).
		if (!catalog.bucketsOf(user.id().value()).contains(bucket)) {
			throw s3Error(403, "AccessDenied", "Este bucket nao e do dono da credencial.");
		}
		// E a credencial escolhida tem de permitir o verbo E o bucket — escopo nulo passa aqui
		// porque a donagem do bucket acima já foi conferida.
		S3Credential credential = credentials.findByOwner(user.id().value(), 20)
			.stream()
			.filter(c -> c.revokedAt() == null && c.allows(verbo))
			.filter(c -> c.allowedBucket() == null || c.allowedBucket().equals(bucket))
			.findFirst()
			.orElseThrow(() -> s3Error(403, "AccessDenied",
				"Nao ha credencial do dono que permita " + verbo + " neste bucket."));
		String secret = credentials.secretFor(credential.id());
		if (secret == null) {
			throw s3Error(503, "ServiceUnavailable",
				"Credencial sem segredo guardado nao pode emitir URL; gere uma nova.");
		}
		return S3Presign.assinar(credential, secret, bucket, key, verbo, expires, AMZ_DATE.format(clock.instant()),
			S3GatewayAuth.header(request, "host"), request.getScheme(), clock.instant());
	}

}