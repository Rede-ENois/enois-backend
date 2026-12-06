package com.socialcoisa.rede.network.adapters.in.web;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.network.application.StorageMultipartService;
import com.socialcoisa.rede.network.domain.S3Credential;
import com.socialcoisa.rede.shared.web.ApiException;

import jakarta.servlet.http.HttpServletRequest;

import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.COPY_SOURCE;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.body;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.clientHeaders;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.instanteS3;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.inteiroOu;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.keyOf;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.noVocabularioDoS3;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.numeroDoParametro;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.query;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.recusarClasseDeArmazenamentoNaoImplementada;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.recusarMetadadoDeObjetoNaoGuardado;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.recusarSseNaoAplicavel;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.s3Error;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.xml;
import static com.socialcoisa.rede.network.adapters.in.web.S3XmlText.entre;

/**
 * O <b>Multipart Upload</b> do gateway S3 (V365): criar, enviar parte, copiar parte, concluir,
 * abortar e listar o que chegou.
 *
 * <p>A conclusão grava pelo mesmo caminho do {@code PUT} simples: nada vira objeto antes de o
 * arquivo inteiro existir. Detalhes de armazenamento em {@link StorageMultipartService} e em
 * {@code 18-storage-gateway-s3.md} §4.2.</p>
 */
@RestController
@RequestMapping("/s3")
class S3MultipartController {

	private final StorageMultipartService multipart;
	private final S3ObjectCopy copia;
	private final S3GatewayAuth auth;
	private final Clock clock;

	S3MultipartController(StorageMultipartService multipart, S3ObjectCopyBean copiaBean,
			S3GatewayAuthBean authBean, Clock clock) {
		this.multipart = multipart;
		this.copia = copiaBean.copia();
		this.auth = authBean.gatewayAuth();
		this.clock = clock;
	}

	/**
	 * CreateMultipartUpload: {@code POST /{bucket}/{key}?uploads}.
	 *
	 * <p>É o único ponto em que a donagem do bucket é provada por gravação: o multipart cria a chave
	 * como o PUT cria, então a conferência vem depois — se o bucket for de outra conta, o upload é
	 * descartado e a resposta é 403.</p>
	 */
	@RequestMapping(value = "/{bucket}/{*key}", method = RequestMethod.POST, params = "uploads")
	ResponseEntity<String> createMultipart(@PathVariable String bucket, HttpServletRequest request) {
		S3Credential credential = auth.authenticate(request, "PUT");
		// O multipart também prometeria cifra que o gateway não faz (§4.48). Antes do
		// `requireBucket`: com a recusa a chave nunca existe, e a donagem responderia `403`.
		recusarSseNaoAplicavel(request);
		// O multipart também prometeria uma classe que o gateway não faz (§4.49).
		recusarClasseDeArmazenamentoNaoImplementada(request);
		// E um metadado que o catálogo não guarda (§4.51).
		recusarMetadadoDeObjetoNaoGuardado(request);
		S3GatewayAuth.requireBucket(credential, bucket);
		String key = keyOf(request);
		String expires = query(request).get("expires");
		Long validade;
		try {
			validade = expires == null ? null : Long.valueOf(expires);
		}
		catch (NumberFormatException naoEhNumero) {
			throw s3Error(400, "InvalidArgument", "expires precisa ser um numero de segundos.");
		}
		StorageMultipartService.Upload upload;
		try {
			upload = multipart.create(credential.ownerUserId(), credential.id(), bucket, key,
				request.getContentType(), validade);
		}
		catch (ApiException recusado) {
			// `expires` fora do intervalo é recusa do serviço; sem tradução, saía JSON no gateway.
			throw noVocabularioDoS3(recusado);
		}
		var comCabecalhos = upload.comCabeçalhos(clientHeaders(request));
		if (!auth.bucketSemDono(bucket, credential.ownerUserId())) {
			multipart.abort(comCabecalhos.uploadId());
			throw s3Error(403, "AccessDenied", "Este bucket nao e do dono da credencial.");
		}
		S3Xml xml = new S3Xml();
		xml.root("InitiateMultipartUploadResult").element("Bucket", bucket).element("Key", key)
			.element("UploadId", comCabecalhos.uploadId());
		return xml(HttpStatus.OK).body(xml.toString());
	}

	/**
	 * UploadPart: {@code PUT /{bucket}/{key}?partNumber=N&uploadId=...}.
	 *
	 * <p>Com {@code x-amz-copy-source} é o <b>UploadPartCopy</b>: a parte vem de um intervalo da
	 * origem, não do corpo da requisição.</p>
	 *
	 * <p>A credencial é a do upload aberto (e do dono dela) — não uma assinatura nova. É o que impede
	 * que uma parte entre no upload por uma conta que não abriu nenhum.</p>
	 */
	@RequestMapping(value = "/{bucket}/{*key}", method = RequestMethod.PUT, params = {
			"partNumber", "uploadId" })
	ResponseEntity<?> uploadPart(@PathVariable String bucket, HttpServletRequest request) {
		S3Credential credential = auth.authenticate(request, "PUT");
		S3GatewayAuth.requireBucket(credential, bucket);
		Map<String, String> query = query(request);
		var upload = uploadDaChave(credential, bucket, request);
		int numero;
		try {
			numero = Integer.parseInt(query.get("partNumber"));
		}
		catch (NumberFormatException notNumber) {
			throw s3Error(400, "InvalidArgument", "partNumber invalido.");
		}
		String origemDaCopia = request.getHeader(COPY_SOURCE);
		if (origemDaCopia != null && !origemDaCopia.isBlank()) {
			return copia.copiarParte(credential, upload, numero, origemDaCopia, request, multipart, clock);
		}
		// O `Content-Length` é o único tamanho conhecido antes de ler: com ele a cota recusa a parte
		// sem gravar nada; sem ele (corpo em chunks), a conta fecha depois de a parte ser medida.
		String declarado = request.getHeader(HttpHeaders.CONTENT_LENGTH);
		Long anunciado = null;
		if (declarado != null && !declarado.isBlank()) {
			try {
				anunciado = Long.valueOf(declarado.trim());
			}
			catch (NumberFormatException invalido) {
				anunciado = null;
			}
		}
		StorageMultipartService.Part part;
		try {
			part = multipart.receivePart(upload, numero, body(request), anunciado);
		}
		catch (ApiException recusado) {
			throw noVocabularioDoS3(recusado);
		}
		return ResponseEntity.ok().eTag("\"" + part.sha256() + "\"").header(HttpHeaders.CONTENT_LENGTH, "0")
			.build();
	}

	/**
	 * CompleteMultipartUpload: {@code POST /{bucket}/{key}?uploadId=...} com a lista de partes.
	 *
	 * <p>A lista vem em XML ({@code <CompleteMultipartUpload><Part><PartNumber>..}). O corpo só é
	 * montado com as partes nomeadas; parte ausente é {@code InvalidPart} e o upload continua aberto.</p>
	 */
	@RequestMapping(value = "/{bucket}/{*key}", method = RequestMethod.POST, params = "uploadId")
	ResponseEntity<String> completeMultipart(@PathVariable String bucket, HttpServletRequest request)
			throws IOException {
		S3Credential credential = auth.authenticate(request, "PUT");
		S3GatewayAuth.requireBucket(credential, bucket);
		var upload = uploadDaChave(credential, bucket, request);
		List<Parte> pedidas = partesDoXml(body(request));
		StorageMultipartService.Completed concluido;
		try {
			concluido = multipart.complete(upload, pedidas.stream().map(Parte::numero).toList(),
				pedidas.stream().collect(Collectors.toMap(Parte::numero,
					p -> p.etag() == null ? "" : p.etag(), (a, b) -> a)));
		}
		catch (ApiException recusado) {
			// As outras rotas do multipart já traduziam; esta era a única que deixava a recusa vazar
			// como JSON do Control Plane — e é a recusa que o cliente vê depois de enviar tudo (§4.66).
			throw noVocabularioDoS3(recusado);
		}
		S3Xml xml = new S3Xml();
		xml.root("CompleteMultipartUploadResult").element("Location", bucket + "/" + concluido.key())
			.element("Bucket", bucket).element("Key", concluido.key()).element("ETag", "\"" + concluido.etag() + "\"");
		return xml(HttpStatus.OK).body(xml.toString());
	}

	/** AbortMultipartUpload: {@code DELETE /{bucket}/{key}?uploadId=...}. */
	@RequestMapping(value = "/{bucket}/{*key}", method = RequestMethod.DELETE, params = "uploadId")
	ResponseEntity<Void> abortMultipart(@PathVariable String bucket, HttpServletRequest request) {
		S3Credential credential = auth.authenticate(request, "DELETE");
		S3GatewayAuth.requireBucket(credential, bucket);
		var upload = uploadDaChave(credential, bucket, request);
		multipart.abort(upload.uploadId());
		return ResponseEntity.noContent().build();
	}

	/**
	 * O upload do {@code uploadId}, <b>conferindo que é desta chave</b>.
	 *
	 * <p>O {@code uploadId} identifica o upload; a rota identifica o objeto. As duas coisas têm de
	 * coincidir, e a S3 responde {@code 404 NoSuchUpload} quando não coincidem — para a chave pedida,
	 * aquele upload não existe.</p>
	 *
	 * <p><b>Antes:</b> {@code UploadPart} e {@code CompleteMultipartUpload} conferiam; {@code ListParts}
	 * e {@code AbortMultipartUpload} não. O {@code ListParts} de uma chave errada devolvia as partes de
	 * <b>outro</b> arquivo com {@code 200}, e o {@code Abort} de uma chave errada <b>apagava</b> o upload
	 * — um bug de concatenação de chave no cliente destruía o trabalho de outro arquivo. Reunir a
	 * conferência num só ponto é o que impede a divergência de voltar pela terceira rota.</p>
	 */
	private StorageMultipartService.Upload uploadDaChave(S3Credential credential, String bucket,
			HttpServletRequest request) {
		StorageMultipartService.Upload upload;
		try {
			upload = multipart.require(query(request).get("uploadId"), credential.ownerUserId());
		}
		catch (ApiException recusado) {
			// Upload inexistente, de outra conta ou vencido: o SDK precisa do XML para saber que é
			// `NoSuchUpload` e recomeçar — em JSON ele trata como falha de rede.
			throw noVocabularioDoS3(recusado);
		}
		if (!upload.bucket().equals(bucket) || !upload.key().equals(keyOf(request))) {
			throw s3Error(404, "NoSuchUpload", "O upload informado nao e desta chave.");
		}
		return upload;
	}

	/** ListParts: {@code GET /{bucket}/{key}?uploadId=...} — o cliente confere o que já chegou. */
	@RequestMapping(value = "/{bucket}/{*key}", method = RequestMethod.GET, params = "uploadId")
	ResponseEntity<String> listParts(@PathVariable String bucket, HttpServletRequest request) {
		S3Credential credential = auth.authenticate(request, "LIST");
		S3GatewayAuth.requireBucket(credential, bucket);
		var upload = uploadDaChave(credential, bucket, request);
		Map<String, String> query = query(request);
		// `part-number-marker` é EXCLUSIVO no S3: a próxima página começa depois dele. Sem isso o
		// cliente que pagina recebia a mesma parte na primeira e na segunda página, e a lista sem
		// `IsTruncated` fazia ele parar convencido de que tinha visto tudo.
		int depoisDe = inteiroOu(query.get("part-number-marker"), 0);
		// `max-parts` ausente ou ilegível é 1000; zero ou negativo cai no mesmo 1000 (o serviço já
		// aplica esse piso). O `<MaxParts>` ecoa o valor APLICADO, não o pedido: antes, com
		// `max-parts=0` a resposta dizia `<MaxParts>0</MaxParts>` e mandava 1000 partes — o XML se
		// contradizia, e o cliente que soma páginas pelo `<MaxParts>` contava errado (§4.54).
		int maxParts = inteiroOu(query.get("max-parts"), 1000);
		int tetoDePartes = maxParts <= 0 ? 1000 : Math.min(maxParts, 1000);
		var pagina = multipart.paginaDePartes(upload.uploadId(), depoisDe, tetoDePartes);
		S3Xml xml = new S3Xml();
		xml.root("ListPartsResult").element("Bucket", bucket).element("Key", upload.key())
			.element("UploadId", upload.uploadId())
			.element("PartNumberMarker", depoisDe).element("MaxParts", tetoDePartes)
			.element("IsTruncated", pagina.truncada());
		for (var part : pagina.partes()) {
			xml.open("Part").element("PartNumber", part.number()).element("ETag", "\"" + part.sha256() + "\"")
				.element("Size", part.bytes()).close("Part");
		}
		if (pagina.truncada() && !pagina.partes().isEmpty()) {
			xml.element("NextPartNumberMarker", pagina.partes().get(pagina.partes().size() - 1).number());
		}
		xml.close("ListPartsResult");
		return xml(HttpStatus.OK).body(xml.toString());
	}

	/**
	 * ListMultipartUploads: {@code GET /{bucket}?uploads} — o que ficou aberto no bucket.
	 *
	 * <p><b>Antes:</b> a rota caía no {@code ListObjects}, que ignora o subrecurso e responde um
	 * {@code <ListBucketResult>} com os objetos. O cliente que pede os multiparts recebia uma lista de
	 * objetos <b>silenciosamente errada</b> — `aws s3api list-multipart-uploads` e o `rclone` que
	 * procuram upload órfão não achavam nada, e as partes abandonadas seguiam ocupando disco até a
	 * varredura de lixo.</p>
	 *
	 * <p><b>Agora:</b> {@code 200} com {@code <Upload><Key>…</Key><UploadId>…</UploadId><Initiated>…}
	 * por upload em aberto <b>do dono da credencial</b>; {@code prefix} filtra. Upload de outra conta
	 * não aparece — é omitido, não vira erro.</p>
	 */
	@GetMapping(value = "/{bucket}", params = "uploads")
	ResponseEntity<String> listMultipartUploads(@PathVariable String bucket, HttpServletRequest request) {
		S3Credential credential = auth.authenticate(request, "LIST");
		S3GatewayAuth.requireBucket(credential, bucket);
		auth.requireBucketDoDono(credential, bucket);
		Map<String, String> consulta = query(request);
		// Teto e marcadores como o S3 (§4.64): o valor aplicado é o que a resposta ecoa, e o
		// `IsTruncated` reflete se há mais — não é constante.
		int teto = StorageMultipartService.tetoDeUploads(numeroDoParametro(consulta.get("max-uploads"), 1000));
		var pagina = multipart.paginaDeAbertos(bucket, credential.ownerUserId(), consulta.get("prefix"),
			consulta.get("key-marker"), consulta.get("upload-id-marker"), teto);
		S3Xml xml = new S3Xml();
		xml.root("ListMultipartUploadsResult").element("Bucket", bucket)
			.element("MaxUploads", Integer.toString(teto))
			.element("IsTruncated", pagina.truncada() ? "true" : "false");
		if (pagina.truncada() && !pagina.uploads().isEmpty()) {
			var ultimo = pagina.uploads().get(pagina.uploads().size() - 1);
			xml.element("NextKeyMarker", ultimo.key()).element("NextUploadIdMarker", ultimo.uploadId());
		}
		for (var upload : pagina.uploads()) {
			xml.open("Upload")
				.element("Key", upload.key())
				.element("UploadId", upload.uploadId())
				.element("Initiated", instanteS3(upload.createdAt()))
				.close("Upload");
		}
		return xml(HttpStatus.OK).body(xml.toString());
	}

	/** Uma {@code <Part>} do CompleteMultipartUpload: o número e o ETag que o cliente conferiu. */
	record Parte(int numero, String etag) {
	}

	/**
	 * A lista de partes do CompleteMultipartUpload, na ordem em que o cliente mandou.
	 *
	 * <p>O {@code <ETag>} de cada {@code <Part>} é lido junto do número. O S3 exige que ele seja o da
	 * parte que chegou; antes era descartado, e um cliente que montava o XML com o ETag de outra parte
	 * recebia {@code 200} com bytes que ele não conferiu.</p>
	 *
	 * <p><b>Divergência do S3:</b> aqui, {@code <Part>} sem {@code <ETag>} é aceito e o número basta — é
	 * o que mandam os clientes que não conferem. A AWS responde {@code MalformedXML} nesse caso; a
	 * tolerância é deliberada (não quebra cliente que já funcionava) e o teste dela está em
	 * {@code S3MultipartTests}.</p>
	 *
	 * <p><b>Sem regex:</b> o recorte era uma única expressão com {@code \\s*} guloso ao lado de
	 * {@code [^<]*?} sobre o corpo inteiro — retrocesso sobre entrada do chamador, marcado pelo CodeQL.
	 * A varredura linear abaixo é {@code O(n)} por construção e não depende do tamanho da entrada.</p>
	 */
	private static List<Parte> partesDoXml(InputStream body) throws IOException {
		String texto = new String(body.readAllBytes(), StandardCharsets.UTF_8);
		List<Parte> partes = new ArrayList<>();
		int cursor = 0;
		while (true) {
			int abre = texto.indexOf("<Part>", cursor);
			if (abre < 0) {
				break;
			}
			int fecha = texto.indexOf("</Part>", abre);
			if (fecha < 0) {
				break;
			}
			// O trecho de UM `Part`, não o documento: cada `indexOf` começa de pelo menos onde o
			// anterior parou, então o custo é linear no total.
			String trecho = texto.substring(abre + "<Part>".length(), fecha);
			String numero = entre(trecho, "<PartNumber>", "</PartNumber>");
			if (numero == null) {
				throw s3Error(400, "MalformedXML", "Part sem PartNumber.");
			}
			String etag = entre(trecho, "<ETag>", "</ETag>");
			int numeroDaParte;
			try {
				numeroDaParte = Integer.parseInt(numero.trim());
			}
			catch (NumberFormatException naoEhNumero) {
				// O `PartNumber` ilegível é XML malformado, e a recusa sai no vocabulário do S3:
				// sem esta tradução, a `NumberFormatException` subia como `IllegalArgumentException`
				// e o cliente recebia o `ErrorResponse` JSON do Control Plane num gateway S3.
				throw s3Error(400, "MalformedXML", "PartNumber invalido.");
			}
			partes.add(new Parte(numeroDaParte,
				etag == null ? null : etag.replace("\"", "").trim()));
			cursor = fecha + "</Part>".length();
		}
		if (partes.isEmpty()) {
			throw s3Error(400, "MalformedXML", "CompleteMultipartUpload sem partes.");
		}
		return partes;
	}

}