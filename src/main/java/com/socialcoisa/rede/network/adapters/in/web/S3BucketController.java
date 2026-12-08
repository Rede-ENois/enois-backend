package com.socialcoisa.rede.network.adapters.in.web;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.network.application.StorageCatalogService;
import com.socialcoisa.rede.network.application.StorageVersionService;
import com.socialcoisa.rede.network.application.port.out.S3CredentialRepository;
import com.socialcoisa.rede.network.application.port.out.StorageCatalogRepository;
import com.socialcoisa.rede.network.domain.S3Credential;
import com.socialcoisa.rede.network.domain.StorageBucketPolicy;
import com.socialcoisa.rede.network.domain.StorageObject;

import jakarta.servlet.http.HttpServletRequest;

import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.comVocabularioDoS3;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.lastModified;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.noVocabularioDoS3;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.query;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.recusarSubrecursoNoBucket;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.s3Error;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.xml;

/**
 * As operações de <b>bucket</b> do gateway S3: listar, criar, apagar, o {@code HEAD}, o
 * {@code ?location}, a ACL, a política de varredura e a listagem de objetos ({@code ListObjects} v1
 * e v2).
 *
 * <p>A listagem de objetos mora aqui — e não no controller de objeto — porque o recurso dela é o
 * bucket: a consulta pode filtrar chaves, mas a resposta é a página do bucket.</p>
 *
 * <p>O contrato completo está em {@code 18-storage-gateway-s3.md}.</p>
 */
@RestController
@RequestMapping("/s3")
class S3BucketController {

	/** Teto de chaves por página, igual ao S3. */
	private static final int MAX_KEYS = 1000;

	/** O teto do `DeleteObjects` do S3: mais de mil chaves num POST é recusa do protocolo. */
	private static final int MAX_DELETE_OBJECTS = 1000;

	private final S3CredentialRepository credentials;
	private final StorageCatalogRepository catalog;
	private final StorageCatalogService storage;
	/**
	 * A política do bucket: o {@code CreateBucket} grava a linha que registra o criador como dono
	 * (é ali que o nome é conferido), e ela é lida de novo para reconhecer o dono do bucket.
	 */
	private final StorageVersionService versions;
	private final S3GatewayAuth auth;

	S3BucketController(S3CredentialRepository credentials, StorageCatalogRepository catalog,
			StorageCatalogService storage, StorageVersionService versions, S3GatewayAuthBean authBean) {
		this.credentials = credentials;
		this.catalog = catalog;
		this.storage = storage;
		this.versions = versions;
		this.auth = authBean.gatewayAuth();
	}

	/** ListBuckets: só os buckets com objeto do dono da credencial. */
	@GetMapping("/")
	ResponseEntity<String> listBuckets(HttpServletRequest request) {
		S3Credential credential = auth.authenticate(request, "LIST");
		List<String> buckets = catalog.bucketsOf(credential.ownerUserId());
		S3Xml xml = new S3Xml();
		xml.root("ListAllMyBucketsResult").open("Buckets");
		for (String bucket : buckets) {
			xml.open("Bucket").element("Name", bucket).close("Bucket");
		}
		xml.close("Buckets").close("ListAllMyBucketsResult");
		return xml(HttpStatus.OK).body(xml.toString());
	}

	/** ListObjectsV2 ({@code ?list-type=2}) e ListObjects v1. */
	@GetMapping("/{bucket}")
	ResponseEntity<String> listObjects(@PathVariable String bucket, HttpServletRequest request) {
		S3Credential credential = auth.authenticate(request, "LIST");
		S3GatewayAuth.requireBucket(credential, bucket);
		auth.requireBucketDoDono(credential, bucket);
		Map<String, String> query = query(request);
		boolean v2 = "2".equals(query.get("list-type"));
		int maxKeys = parseMaxKeys(query.get("max-keys"));
		// `continuation-token` (v2) e `marker` (v1) são a mesma coisa: a chave da última página.
		// `start-after` (só no V2) é a chave de partida de quem começa a varredura no meio; era
		// ignorado, e o cliente que retomava a partir de uma chave relistava tudo o que já tinha.
		// Quando há `continuation-token`, ele manda: o token já diz onde continuar, e o S3 ignora o
		// `start-after` nesse caso.
		// O token é opaco e assinado com o segredo da credencial e o bucket (§4.53): só vale o que este
		// gateway emitiu para este bucket. Lixo (ou token de outro bucket) é `400`, não "acabou".
		String after = v2
			? (query.get("continuation-token") != null
				? tokenDeContinuacao(credential, bucket, query.get("continuation-token")) : query.get("start-after"))
			: query.get("marker");
		String prefix = query.get("prefix");
		String delimiter = query.get("delimiter");
		// `delimiter` vazio é "sem agrupamento" na prática; o parâmetro do S3 é de um caractere.
		if (delimiter != null && delimiter.isEmpty()) {
			delimiter = null;
		}
		// Uma linha a mais do que a página: é ela que diz se há próxima. "Página cheia" e "há mais"
		// eram a mesma conta antes, e um bucket com exatamente `max-keys` objetos saía truncado com
		// token, mandando o cliente pedir uma página que não existia.
		//
		// Com `delimiter`, cada grupo de subpasta conta como UMA entrada no `MaxKeys` — é assim no
		// S3. Um grupo consome várias linhas do banco, então a leitura pede mais linhas quando há
		// agrupamento: pedir só `maxKeys + 1` faria uma página curta com `IsTruncated=false` mesmo
		// havendo objetos depois do último grupo lido.
		int busca = delimiter == null ? maxKeys + 1 : Math.min(StorageCatalogService.MAX_LIST_LIMIT, (maxKeys + 1) * 10);
		List<StorageObject> achados = storage.list(bucket, prefix, after, busca, true);
		boolean talvezMais = achados.size() > (delimiter == null ? maxKeys : busca - 1);

		List<StorageObject> chaves = new ArrayList<>();
		LinkedHashSet<String> grupos = new LinkedHashSet<>();
		int contados = 0;
		String ultimoEmitido = null;
		boolean truncated = false;
		for (StorageObject object : achados) {
			String grupo = delimiter == null ? null : grupoDe(object.key(), prefix, delimiter);
			// O grupo já emitido não gasta entrada: todas as chaves dele só confirmam o mesmo prefixo.
			if (grupo != null && grupos.contains(grupo)) {
				ultimoEmitido = grupo;
				continue;
			}
			if (contados >= maxKeys) {
				truncated = true;
				break;
			}
			contados++;
			ultimoEmitido = grupo == null ? object.key() : grupo;
			if (grupo == null) {
				chaves.add(object);
			}
			else {
				grupos.add(grupo);
			}
		}
		// Sem linha extra e já no teto de linhas lidas: pode haver mais depois.
		if (!truncated && chaves.size() + grupos.size() >= maxKeys && talvezMais) {
			truncated = true;
		}

		S3Xml xml = new S3Xml();
		xml.root("ListBucketResult").element("Name", bucket);
		if (prefix != null) {
			xml.element("Prefix", prefix);
		}
		if (delimiter != null) {
			xml.element("Delimiter", delimiter);
		}
		xml.element("MaxKeys", maxKeys).element("KeyCount", contados).element("IsTruncated", truncated);
		if (truncated && ultimoEmitido != null) {
			xml.element(v2 ? "NextContinuationToken" : "NextMarker",
				v2 ? emitirTokenDeContinuacao(credential, bucket, ultimoEmitido) : ultimoEmitido);
		}
		for (StorageObject object : chaves) {
			xml.open("Contents").element("Key", object.key())
				.element("LastModified", lastModified(object))
				.element("ETag", "\"" + (object.sha256() == null ? "" : object.sha256()) + "\"")
				.element("Size", object.bytes() == null ? 0 : object.bytes()).element("StorageClass", "STANDARD")
				.close("Contents");
		}
		for (String grupo : grupos) {
			xml.open("CommonPrefixes").element("Prefix", grupo).close("CommonPrefixes");
		}
		xml.close("ListBucketResult");
		return xml(HttpStatus.OK).body(xml.toString());
	}

	/**
	 * O prefixo comum de uma chave com {@code delimiter}: o trecho até a <b>primeira</b> ocorrência
	 * do delimitador depois do {@code prefix} pedido, inclusive.
	 *
	 * <p>Chave que não tem o delimitador depois do prefixo não forma grupo — ela é conteúdo do
	 * prefixo (é o caso de {@code fotos/raiz.jpg} pedindo {@code prefix=fotos/&delimiter=/}).</p>
	 */
	static String grupoDe(String key, String prefix, String delimiter) {
		int inicio = prefix == null ? 0 : prefix.length();
		if (key.length() <= inicio) {
			return null;
		}
		int achado = key.indexOf(delimiter, inicio);
		return achado < 0 ? null : key.substring(0, achado + delimiter.length());
	}

	/**
	 * DeleteBucket: {@code 204} quando o bucket não tem objeto vivo; {@code 409 BucketNotEmpty} quando
	 * tem, como o S3.
	 *
	 * <p><b>Antes:</b> respondia {@code 501 NotImplemented} em <b>todos</b> os casos, com a
	 * justificativa "não há bucket vazio a apagar". A premissa estava errada: bucket existe enquanto
	 * tem objeto <b>vivo</b> ({@code bucketsOf} filtra {@code state <> 'DELETED'}), então um bucket
	 * cujas chaves foram todas removidas continuava em {@code ListBuckets} e o cliente não tinha como
	 * tirá-lo. A rota também recusava com {@code 403} um bucket que só tinha lápides, porque a
	 * conferência de dono usa a mesma lista de vivos: o dono "perdia" o próprio bucket ao esvaziá-lo.</p>
	 *
	 * <p><b>Agora:</b> a donagem de um bucket <b>esvaziado</b> é provada pelo que sobrou no catálogo
	 * (as lápides), não só pelos vivos. Sem nada vivo e com lápides do dono → {@code 204}. Bucket
	 * que o dono nunca gravou continua {@code 403}: não é dele.</p>
	 */
	@DeleteMapping("/{bucket}")
	ResponseEntity<Void> deleteBucket(@PathVariable String bucket, HttpServletRequest request) {
		S3Credential credential = auth.authenticate(request, "DELETE");
		// `DELETE ?cors`, `?tagging`, `?policy` e apagar a politica daquele subrecurso, nao o bucket.
		recusarSubrecursoNoBucket(request, bucket);
		S3GatewayAuth.requireBucket(credential, bucket);
		requireBucketDoDonoOuEsvaziado(credential, bucket);
		List<StorageObject> vivos = storage.list(bucket, null, null, 1);
		if (!vivos.isEmpty()) {
			throw new com.socialcoisa.rede.shared.web.ApiException(409, "BucketNotEmpty", "O bucket ainda tem objetos.");
		}
		// O bucket já "não existe" para o dono: nada vivo, nada listado. O 204 é a confirmação do S3.
		return ResponseEntity.noContent().build();
	}

	/**
	 * Donagem para o {@code DELETE} do bucket: vale o bucket que o dono tem <b>hoje</b> ou o que ele
	 * <b>esvaziou</b>.
	 *
	 * <p>{@code bucketsOf} conta só objeto vivo — é a resposta certa para ler e gravar, mas errada
	 * para apagar: depois da última lápide o dono deixaria de ver o próprio bucket e receberia
	 * {@code 403} ao tentar removê-lo. O que prova a donagem aqui é a autoria do que está no
	 * catálogo, vivo ou como lápide.</p>
	 */
	private void requireBucketDoDonoOuEsvaziado(S3Credential credential, String bucket) {
		if (catalog.bucketHasObjectsOf(bucket, credential.ownerUserId())) {
			return;
		}
		throw s3Error(403, "AccessDenied", "Este bucket nao e do dono da credencial.");
	}

	/**
	 * DeleteObjects: {@code POST /{bucket}?delete} apaga até 1000 chaves num único pedido.
	 *
	 * <p><b>Antes:</b> a rota não existia — `aws s3 rm --recursive` e o `rclone delete` mandam um POST
	 * com o XML das chaves e o gateway respondia {@code 500 INTERNAL_ERROR} (nenhum handler para o
	 * verbo naquele caminho). A limpeza em massa não tinha como acontecer: pagar uma requisição por
	 * chave num bucket grande é o caminho que o protocolo evita de propósito.</p>
	 *
	 * <p><b>Agora:</b> cada {@code <Object><Key>} vira uma lápide pelo mesmo {@code delete} do
	 * {@code DELETE}; chave inexistente sai como {@code <Deleted>} (apagar o que não há é sucesso no
	 * S3); chave de outra conta sai em {@code <Error>} com {@code AccessDenied} e não é tocada;
	 * {@code <Quiet>true</Quiet>} silencia os {@code <Deleted>}. Mais de 1000 chaves, ou nenhuma, é
	 * {@code 400 MalformedXML}.</p>
	 */
	@RequestMapping(value = "/{bucket}", method = RequestMethod.POST, params = "delete")
	ResponseEntity<String> deleteObjects(@PathVariable String bucket, HttpServletRequest request)
			throws java.io.IOException {
		S3Credential credential = auth.authenticate(request, "DELETE");
		S3GatewayAuth.requireBucket(credential, bucket);
		// A mesma guarda do DELETE de uma chave: num bucket de outra conta, nada é apagado — nem as
		// chaves que a credencial criou lá antes de o bucket mudar de dono.
		requireBucketDoDonoOuEsvaziado(credential, bucket);
		String texto = new String(S3GatewaySupport.body(request).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
		String quietoXml = S3XmlText.entre(texto, "<Quiet>", "</Quiet>");
		boolean quieto = quietoXml != null && "true".equalsIgnoreCase(quietoXml.trim());
		// Varredura linear: `<Object>(.*?)</Object>` sobre o corpo do chamador é o ReDoS que o CodeQL
		// marca, e o recorte por `indexOf` é O(n) por construção.
		List<String> chaves = new ArrayList<>();
		for (String objeto : S3XmlText.trechosDe(texto, "Object")) {
			String chave = S3XmlText.entre(objeto, "<Key>", "</Key>");
			if (chave != null) {
				chaves.add(S3GatewaySupport.decodeXml(chave));
			}
		}
		if (chaves.isEmpty()) {
			throw s3Error(400, "MalformedXML", "DeleteObjects sem objetos.");
		}
		if (chaves.size() > MAX_DELETE_OBJECTS) {
			throw s3Error(400, "MalformedXML",
				"DeleteObjects aceita no maximo " + MAX_DELETE_OBJECTS + " chaves por pedido.");
		}
		S3Xml xml = new S3Xml();
		xml.root("DeleteResult");
		for (String chave : chaves) {
			try {
				// A mesma régua do DELETE de uma chave: só o objeto do dono da credencial sai.
				StorageObject objeto_ = comVocabularioDoS3(() -> storage.requireDownloadable(bucket, chave, "DELETE"));
				if (!credential.ownerUserId().equals(objeto_.createdBy())) {
					throw s3Error(403, "AccessDenied", "O objeto nao e do dono da credencial.");
				}
				storage.delete(credential.ownerUserId(), bucket, chave);
				if (!quieto) {
					xml.open("Deleted").element("Key", chave).close("Deleted");
				}
			}
			catch (com.socialcoisa.rede.shared.web.ApiException recusado) {
				if (recusado.status() == 404) {
					// Idempotência: apagar o que já não existe é sucesso, e o S3 responde assim.
					if (!quieto) {
						xml.open("Deleted").element("Key", chave).close("Deleted");
					}
					continue;
				}
				xml.open("Error").element("Key", chave).element("Code", "AccessDenied")
					.element("Message", "O objeto nao pode ser apagado por esta credencial.").close("Error");
			}
		}
		xml.close("DeleteResult");
		return xml(HttpStatus.OK).body(xml.toString());
	}

	/**
	 * GetBucketAcl: {@code GET /{bucket}?acl}.
	 *
	 * <p><b>Antes:</b> caía no {@code ListObjects} e respondia {@code 200 <ListBucketResult>}. O
	 * {@code aws s3api get-bucket-acl} lia uma lista de arquivos como se fosse a ACL do bucket.</p>
	 *
	 * <p><b>Agora:</b> {@code <AccessControlPolicy>} com o dono da credencial e um grant
	 * {@code FULL_CONTROL} para ele. É a verdade do Storage: um bucket tem <b>um</b> dono, sem ACL por
	 * usuário — expor isso é mais honesto que inventar grantees.</p>
	 */
	@GetMapping(value = "/{bucket}", params = "acl")
	ResponseEntity<String> getBucketAcl(@PathVariable String bucket, HttpServletRequest request) {
		S3Credential credential = auth.authenticate(request, "LIST");
		S3GatewayAuth.requireBucket(credential, bucket);
		auth.requireBucketDoDono(credential, bucket);
		S3Xml xml = new S3Xml();
		xml.root("AccessControlPolicy").open("Owner")
			.element("ID", credential.ownerUserId())
			.element("DisplayName", credential.ownerUserId())
			.close("Owner")
			.open("AccessControlList").open("Grant")
			.open("Grantee").attribute("xsi", "http://www.w3.org/2001/XMLSchema-instance", "type", "CanonicalUser")
			.element("ID", credential.ownerUserId())
			.element("DisplayName", credential.ownerUserId())
			.close("Grantee")
			.element("Permission", "FULL_CONTROL")
			.close("Grant").close("AccessControlList");
		return xml(HttpStatus.OK).body(xml.toString());
	}

	/**
	 * GetBucketPolicy: {@code GET /{bucket}?policy}.
	 *
	 * <p><b>Antes:</b> caía no {@code ListObjects} e respondia {@code 200 <ListBucketResult>} — o
	 * {@code get-bucket-policy} lia objetos como política.</p>
	 *
	 * <p><b>Agora:</b> {@code 404 NoSuchBucketPolicy}, o "não há política" do S3. O gateway não aceita
	 * política de recurso: quem manda é a donagem (§4 do brief), e devolver um documento vazio ou
	 * inventado seria pior que a ausência declarada.</p>
	 */
	@GetMapping(value = "/{bucket}", params = "policy")
	ResponseEntity<Void> getBucketPolicy(@PathVariable String bucket, HttpServletRequest request) {
		S3Credential credential = auth.authenticate(request, "LIST");
		S3GatewayAuth.requireBucket(credential, bucket);
		auth.requireBucketDoDono(credential, bucket);
		throw s3Error(404, "NoSuchBucketPolicy",
			"Este bucket nao tem politica de recurso; o acesso e do dono da credencial.");
	}

	/**
	 * CreateBucket: {@code PUT /{bucket}}, o `aws s3 mb` e o `rclone mkdir`.
	 *
	 * <p><b>Antes:</b> a rota caía no {@code PutObject} e respondia
	 * {@code 400 InvalidRequest "Informe o bucket e a chave"}. O primeiro comando de qualquer fluxo de
	 * upload falhava, e o cliente que cria o bucket antes de gravá-lo (o jeito normal do S3) não tinha
	 * caminho.</p>
	 *
	 * <p><b>Agora:</b> registra o bucket no catálogo para o dono da credencial. Criar de novo o mesmo
	 * bucket do mesmo dono é <b>200</b> idempotente ({@code BucketAlreadyOwnedByYou} é sucesso no S3);
	 * nome que já é de outra conta é {@code 409 BucketAlreadyExists} e não muda o dono.</p>
	 *
	 * <p>O Storage não tem tabela de donos de bucket: o dono vem dos objetos ({@code bucketsOf}), e a
	 * linha em {@code network_storage_buckets} leva o criador em {@code updated_by} — é o que permite
	 * responder 409 antes de o bucket ter o primeiro objeto.</p>
	 */
	@RequestMapping(value = "/{bucket}", method = RequestMethod.PUT)
	ResponseEntity<Void> createBucket(@PathVariable String bucket, HttpServletRequest request) {
		S3Credential credential = auth.authenticate(request, "PUT");
		S3GatewayAuth.requireBucket(credential, bucket);
		String donoAtual = donoDoBucketRegistrado(bucket);
		if (donoAtual != null && !donoAtual.equals(credential.ownerUserId())) {
			throw s3Error(409, "BucketAlreadyExists",
				"O bucket ja existe em outra conta.");
		}
		if (donoAtual == null) {
			// O nome é conferido aqui — e não só no primeiro objeto (§4.55): `PUT /com_underline`
			// respondia 200 e registrava o bucket com um nome que o S3 recusa como host.
			try {
				versions.putBucketPolicy(credential.ownerUserId(), bucket, false, null, null);
			}
			catch (com.socialcoisa.rede.shared.web.ApiException recusado) {
				throw noVocabularioDoS3(recusado);
			}
		}
		return ResponseEntity.ok().build();
	}

	/** HeadBucket: {@code HEAD /{bucket}} — o SDK confirma o bucket antes de gravar. */
	@RequestMapping(value = "/{bucket}", method = RequestMethod.HEAD)
	ResponseEntity<Void> headBucket(@PathVariable String bucket, HttpServletRequest request) {
		S3Credential credential = auth.authenticate(request, "LIST");
		S3GatewayAuth.requireBucket(credential, bucket);
		// 404 para o que não é do dono, como o S3: o HEAD não revela a existência de bucket alheio.
		// A régua é a DO GATEWAY (§4.65): criador registrado, objeto vivo ou lápide do dono — a mesma
		// do `GET` do bucket, do `?location`, do `?list-type=2` e do `PUT`. Com só o criador
		// registrado, o bucket que nasceu do primeiro upload e perdeu o último objeto respondia 404
		// no HEAD e 200 em todo o resto, para a mesma credencial — e o cliente que usa o HeadBucket
		// como sonda de existência concluía que o bucket sumiu.
		boolean nosso;
		try {
			auth.requireBucketDoDono(credential, bucket);
			nosso = true;
		}
		catch (S3ApiException naoEhDoDono) {
			nosso = credential.ownerUserId().equals(donoDoBucketRegistrado(bucket));
		}
		return nosso ? ResponseEntity.ok().build() : ResponseEntity.notFound().build();
	}

	/** GetBucketLocation: {@code GET /{bucket}?location} — a região do gateway. */
	@GetMapping(value = "/{bucket}", params = "location")
	ResponseEntity<String> bucketLocation(@PathVariable String bucket, HttpServletRequest request) {
		S3Credential credential = auth.authenticate(request, "LIST");
		S3GatewayAuth.requireBucket(credential, bucket);
		// O criador registrado conta como dono mesmo antes do primeiro objeto (o bucket nasce no
		// CreateBucket); depois disso vale a mesma régua do resto do gateway.
		if (!credential.ownerUserId().equals(donoDoBucketRegistrado(bucket))) {
			auth.requireBucketDoDono(credential, bucket);
		}
		S3Xml xml = new S3Xml();
		xml.root("LocationConstraint").text(S3GatewaySupport.REGION);
		return xml(HttpStatus.OK).body(xml.toString());
	}

	/**
	 * O dono registrado do bucket: o <b>criador</b>, gravado em {@code owner_user_id} no
	 * {@code CreateBucket} e nunca reescrito — quem configura a política depois não vira dono. Sem
	 * criador registrado (bucket anterior à coluna), o dono do primeiro objeto vivo: o bucket que
	 * nasceu do primeiro upload, de quem só sobe objeto sem {@code CreateBucket}.
	 */
	private String donoDoBucketRegistrado(String bucket) {
		return catalog.bucketPolicy(bucket).map(StorageBucketPolicy::ownerUserId)
			.filter(criador -> criador != null && !criador.isBlank())
			.or(() -> catalog.ownerDoBucket(bucket))
			.orElse(null);
	}

	/**
	 * Emite o {@code NextContinuationToken}: a última chave emitida, assinada com o segredo da
	 * credencial e o bucket (§4.53).
	 *
	 * <p><b>Antes:</b> o token era a última chave <b>em claro</b>, usada como posição sem conferência
	 * nenhuma. Qualquer string virava posição: {@code continuation-token=lixo} respondia {@code 200}
	 * com lista vazia, e o cliente concluía que o bucket acabou; o token de um bucket servia no outro.</p>
	 *
	 * <p><b>Agora:</b> {@code base64(posição)} + {@code "."} + HMAC-SHA-256 de "bucket posição"
	 * truncado. O que não confere é {@code 400 InvalidArgument}. Não é um MAC de segurança de dados —
	 * é a prova de que o token veio daqui, para este bucket, com esta credencial.</p>
	 */
	private String emitirTokenDeContinuacao(S3Credential credential, String bucket, String ultimaChave) {
		String segredo = segredoDoToken(credential);
		String corpo = java.util.Base64.getUrlEncoder().withoutPadding()
			.encodeToString(ultimaChave.getBytes(java.nio.charset.StandardCharsets.UTF_8));
		return corpo + "." + assinaturaDoToken(segredo, bucket, ultimaChave);
	}

	/**
	 * O segredo que assina o token: o mesmo com que a requisição foi verificada.
	 *
	 * <p>A requisição de listagem passou pela SigV4 com este segredo; chegar aqui sem ele é a
	 * credencial inconsistente na base, não o cliente. Devolver um token que o leitor recusa seria
	 * uma paginação que morre na segunda página.</p>
	 */
	private String segredoDoToken(S3Credential credential) {
		String segredo = credentials.secretFor(credential.id());
		if (segredo == null) {
			throw s3Error(403, "SignatureDoesNotMatch",
				"Credencial sem segredo guardado nao pode assinar; gere uma nova.");
		}
		return segredo;
	}

	/** A posição de uma `continuation-token`, ou {@code 400} se o token não foi emitido aqui. */
	private String tokenDeContinuacao(S3Credential credential, String bucket, String token) {
		String segredo = segredoDoToken(credential);
		int ponto = token.lastIndexOf('.');
		if (ponto <= 0 || ponto == token.length() - 1) {
			throw s3Error(400, "InvalidArgument",
				"O continuation-token nao foi emitido por este gateway para este bucket.");
		}
		String chave;
		try {
			chave = new String(java.util.Base64.getUrlDecoder().decode(token.substring(0, ponto)),
				java.nio.charset.StandardCharsets.UTF_8);
		}
		catch (IllegalArgumentException naoEhBase64) {
			throw s3Error(400, "InvalidArgument",
				"O continuation-token nao foi emitido por este gateway para este bucket.");
		}
		// Comparação em tempo fixo: o token é público, mas comparar sem curto-circuito é a regra.
		if (!java.security.MessageDigest.isEqual(
				assinaturaDoToken(segredo, bucket, chave).getBytes(java.nio.charset.StandardCharsets.US_ASCII),
				token.substring(ponto + 1).getBytes(java.nio.charset.StandardCharsets.US_ASCII))) {
			throw s3Error(400, "InvalidArgument",
				"O continuation-token nao foi emitido por este gateway para este bucket.");
		}
		return chave;
	}

	/** HMAC-SHA-256 de {@code bucket + "\n" + chave}, hexadecimal. */
	private static String assinaturaDoToken(String segredo, String bucket, String chave) {
		try {
			javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
			mac.init(new javax.crypto.spec.SecretKeySpec(
				segredo.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
			return java.util.HexFormat.of().formatHex(
				mac.doFinal((bucket + "\n" + chave).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
		}
		catch (java.security.GeneralSecurityException semHmac) {
			throw new IllegalStateException("HmacSHA256 nao disponivel", semHmac);
		}
	}

	/**
	 * {@code max-keys}: ausente é o padrão de 1000, {@code 0} é a página vazia, e o que não é um
	 * inteiro de zero para cima é {@code 400 InvalidArgument}.
	 *
	 * <p><b>Antes:</b> qualquer entrada inválida — {@code abc}, {@code -1}, {@code 1.5} — virava
	 * 1000 em silêncio, e {@code max-keys=0} também. O cliente recebia dados que não pediu e lia
	 * {@code 200}: {@code aws s3 ls --max-items} com valor errado "funcionava".</p>
	 *
	 * <p><b>Agora:</b> só o vazio é padrão; o resto ou é um inteiro válido (limitado ao teto de
	 * {@value #MAX_KEYS}) ou é recusa — inclusive o zero aceito, que é o que o paginador usa para
	 * sondar.</p>
	 */
	private static int parseMaxKeys(String value) {
		if (value == null || value.isBlank()) {
			return MAX_KEYS;
		}
		int parsed;
		try {
			parsed = Integer.parseInt(value.trim());
		}
		catch (NumberFormatException invalido) {
			throw s3Error(400, "InvalidArgument",
				"max-keys precisa ser um inteiro de 0 em diante; veio \'" + value + "\'.");
		}
		if (parsed < 0) {
			throw s3Error(400, "InvalidArgument", "max-keys nao pode ser negativo; veio " + parsed + ".");
		}
		return Math.min(parsed, MAX_KEYS);
	}

}