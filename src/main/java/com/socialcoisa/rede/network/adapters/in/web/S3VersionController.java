package com.socialcoisa.rede.network.adapters.in.web;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.network.application.StorageVersionService;
import com.socialcoisa.rede.network.application.port.out.StorageCatalogRepository;
import com.socialcoisa.rede.network.domain.S3Credential;
import com.socialcoisa.rede.network.domain.StorageBucketPolicy;
import com.socialcoisa.rede.network.domain.StorageObject;
import com.socialcoisa.rede.network.domain.StorageObjectState;

import jakarta.servlet.http.HttpServletRequest;

import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.body;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.instanteS3;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.numeroDoParametro;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.query;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.s3Error;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.xml;
import static com.socialcoisa.rede.network.adapters.in.web.S3XmlText.entre;
import static com.socialcoisa.rede.network.adapters.in.web.S3XmlText.trechosDe;

/**
 * As operações de <b>versionamento e ciclo de vida</b> do gateway S3: {@code ?versioning},
 * {@code ?versions} e {@code ?lifecycle}.
 *
 * <p>São as três que <b>gravam e devolvem a política</b> do bucket — o versionamento e os prazos que
 * o varredor aplica. Ficam juntas porque a política é uma linha só no catálogo: quem lê o
 * versionamento lê o mesmo registro que a listagem de versões filtra e que o ciclo de vida grava.</p>
 */
@RestController
@RequestMapping("/s3")
class S3VersionController {

	/**
	 * A política do bucket e o histórico de versões — tudo o que este controller lê e grava. Serviço
	 * próprio (e não o catálogo): são as duas operações que não tocam em byte de objeto.
	 */
	private final StorageVersionService versions;
	private final S3GatewayAuth auth;

	S3VersionController(StorageVersionService versions, S3GatewayAuthBean authBean) {
		this.versions = versions;
		this.auth = authBean.gatewayAuth();
	}

	/**
	 * GetBucketVersioning: {@code GET /{bucket}?versioning}.
	 *
	 * <p><b>Antes:</b> caía no {@code ListObjects} e respondia um {@code 200 <ListBucketResult>} com
	 * os objetos — documento do tipo errado para quem perguntou o versionamento.</p>
	 *
	 * <p><b>Agora:</b> {@code <VersioningConfiguration>} com {@code <Status>Enabled</Status>} ou
	 * {@code <Status>Suspended</Status>}; bucket nunca configurado sai com o elemento vazio, que é o
	 * "nunca ligado" do S3. {@code Suspended} não apaga o histórico: as versões antigas seguem
	 * listáveis e restauráveis.</p>
	 */
	@GetMapping(value = "/{bucket}", params = "versioning")
	ResponseEntity<String> getBucketVersioning(@PathVariable String bucket, HttpServletRequest request) {
		S3Credential credential = auth.authenticate(request, "LIST");
		S3GatewayAuth.requireBucket(credential, bucket);
		auth.requireBucketDoDono(credential, bucket);
		StorageBucketPolicy politica = versions.bucketPolicy(bucket);
		S3Xml xml = new S3Xml();
		xml.root("VersioningConfiguration");
		// `updatedBy` nulo é "nunca houve política": o S3 responde o elemento vazio, não Suspended.
		if (politica.updatedBy() != null) {
			xml.element("Status", politica.versioning() ? "Enabled" : "Suspended");
		}
		return xml(HttpStatus.OK).body(xml.toString());
	}

	/**
	 * PutBucketVersioning: {@code PUT /{bucket}?versioning}.
	 *
	 * <p><b>Antes:</b> caía no {@code PutObject} e respondia
	 * {@code 400 InvalidRequest "Informe o bucket e a chave"} — não havia jeito de ligar o
	 * versionamento pelo protocolo S3, embora o Storage o tenha desde o V352.</p>
	 *
	 * <p><b>Agora:</b> {@code Enabled} liga e {@code Suspended} desliga; as outras regras da política
	 * (retenção de versão substituída, expiração) são <b>preservadas</b> — este chamado só mexe no
	 * versionamento. Valor que não é nenhum dos dois é {@code 400 MalformedXML}.</p>
	 */
	@RequestMapping(value = "/{bucket}", method = RequestMethod.PUT, params = "versioning")
	ResponseEntity<Void> putBucketVersioning(@PathVariable String bucket, HttpServletRequest request)
			throws IOException {
		S3Credential credential = auth.authenticate(request, "PUT");
		S3GatewayAuth.requireBucket(credential, bucket);
		auth.requireBucketDoDono(credential, bucket);
		String texto = new String(body(request).readAllBytes(), StandardCharsets.UTF_8);
		// Recorte linear do <VersioningConfiguration>, não regex sobre o corpo: `.*` casava o ÚLTIMO
		// <Status> do documento (um `<Rule><Status>` depois da configuração), e a regex sobre o corpo
		// do chamador é o ReDoS que o CodeQL marca. A abertura pode carregar `xmlns`.
		int abreConfig = texto.indexOf("<VersioningConfiguration");
		String configuracao = null;
		if (abreConfig >= 0) {
			int fimConfig = texto.indexOf("</VersioningConfiguration>", abreConfig);
			if (fimConfig >= 0) {
				configuracao = texto.substring(texto.indexOf(">", abreConfig) + 1, fimConfig);
			}
		}
		String status = configuracao == null ? null : entre(configuracao, "<Status>", "</Status>");
		if (!"Enabled".equals(status) && !"Suspended".equals(status)) {
			throw s3Error(400, "MalformedXML",
				"O <Status> do versionamento tem de ser Enabled ou Suspended.");
		}
		StorageBucketPolicy atual = versions.bucketPolicy(bucket);
		boolean ligado = "Enabled".equals(status);
		// A retenção de versão substituída só vale com o versionamento ligado (regra do serviço).
		// Ele já recusa a combinação inconsistente; aqui a retenção é zerada ao suspender.
		versions.putBucketPolicy(credential.ownerUserId(), bucket, ligado,
			ligado ? atual.retainSupersededDays() : null, atual.expireAfterDays());
		return ResponseEntity.ok().build();
	}

	/**
	 * ListObjectVersions: {@code GET /{bucket}?versions} — o histórico das chaves do dono.
	 *
	 * <p><b>Antes:</b> a rota caía no {@code ListObjects} e respondia um {@code <ListBucketResult>}
	 * com os objetos correntes e {@code 200}. O {@code aws s3api list-object-versions} mostrava cada
	 * chave uma vez só, e o operador não tinha como ver as versões substituídas ocupando disco.</p>
	 *
	 * <p><b>Agora:</b> {@code 200 <ListVersionsResult>} com um {@code <Version>} por versão e um
	 * {@code <DeleteMarker>} para a lápide — chave, {@code VersionId}, {@code IsLatest}, tamanho,
	 * ETag e data. Só do dono da credencial; {@code prefix} filtra.</p>
	 */
	@GetMapping(value = "/{bucket}", params = "versions")
	ResponseEntity<String> listObjectVersions(@PathVariable String bucket, HttpServletRequest request) {
		S3Credential credential = auth.authenticate(request, "LIST");
		S3GatewayAuth.requireBucket(credential, bucket);
		auth.requireBucketDoDono(credential, bucket);
		Map<String, String> consulta = query(request);
		// Teto e marcadores como o S3 (§4.67): o `<MaxKeys>` ecoa o valor APLICADO, o `IsTruncated`
		// reflete se há mais, e o marcador de versão é o número da versão da última linha emitida.
		int teto = StorageCatalogRepository.tetoDeVersoes(numeroDoParametro(consulta.get("max-keys"), 1000));
		Long versionMarker = null;
		String versionIdMarker = consulta.get("version-id-marker");
		if (versionIdMarker != null) {
			try {
				versionMarker = Long.parseLong(versionIdMarker.trim());
			}
			catch (NumberFormatException naoEhNumero) {
				throw s3Error(400, "InvalidArgument",
					"O version-id-marker do ListObjectVersions e o numero da versao.");
			}
		}
		var pagina = versions.versionsNoBucket(bucket, consulta.get("prefix"), consulta.get("key-marker"),
			versionMarker, teto);
		S3Xml xml = new S3Xml();
		xml.root("ListVersionsResult").element("Name", bucket)
			.element("MaxKeys", Integer.toString(teto))
			.element("IsTruncated", pagina.truncada() ? "true" : "false");
		if (pagina.truncada() && !pagina.versoes().isEmpty()) {
			var ultima = pagina.versoes().get(pagina.versoes().size() - 1);
			xml.element("NextKeyMarker", ultima.key()).element("NextVersionIdMarker", Long.toString(ultima.version()));
		}
		for (StorageObject objeto : pagina.versoes()) {
			if (!credential.ownerUserId().equals(objeto.createdBy())) {
				continue;
			}
			// Lápide não tem tamanho nem ETag: vira <DeleteMarker>, como no S3.
			boolean lapide = objeto.state() == StorageObjectState.DELETED;
			String tag = lapide ? "DeleteMarker" : "Version";
			xml.open(tag)
				.element("Key", objeto.key())
				.element("VersionId", String.valueOf(objeto.version()))
				.element("IsLatest", String.valueOf(objeto.currentVersion()))
				.element("LastModified", instanteS3(objeto.createdAt()))
				.element("ETag", "\"" + objeto.sha256() + "\"")
				.element("Size", String.valueOf(objeto.bytes() == null ? 0 : objeto.bytes()));
			xml.close(tag);
		}
		return xml(HttpStatus.OK).body(xml.toString());
	}

	/**
	 * GetBucketLifecycleConfiguration: {@code GET /{bucket}?lifecycle}.
	 *
	 * <p><b>Antes:</b> caía no {@code ListObjects} e respondia {@code 200 <ListBucketResult>} — o
	 * cliente perguntava o ciclo de vida e recebia a lista de objetos.</p>
	 *
	 * <p><b>Agora:</b> devolve as <b>mesmas</b> regras que o varredor aplica: {@code <Expiration>} vem
	 * do {@code expire_after_days} e {@code <NoncurrentVersionExpiration>} do
	 * {@code retain_superseded_days} da política (V352). Sem política, {@code
	 * <LifecycleConfiguration/>}.</p>
	 */
	@GetMapping(value = "/{bucket}", params = "lifecycle")
	ResponseEntity<String> getBucketLifecycle(@PathVariable String bucket, HttpServletRequest request) {
		S3Credential credential = auth.authenticate(request, "LIST");
		S3GatewayAuth.requireBucket(credential, bucket);
		auth.requireBucketDoDono(credential, bucket);
		StorageBucketPolicy politica = versions.bucketPolicy(bucket);
		S3Xml xml = new S3Xml();
		xml.root("LifecycleConfiguration");
		if (politica.expireAfterDays() != null || politica.retainSupersededDays() != null) {
			xml.open("Rule").element("ID", "enois-padrao").element("Status", "Enabled")
				.open("Filter").element("Prefix", "").close("Filter");
			if (politica.expireAfterDays() != null) {
				xml.open("Expiration").element("Days", String.valueOf(politica.expireAfterDays()))
					.close("Expiration");
			}
			if (politica.retainSupersededDays() != null) {
				xml.open("NoncurrentVersionExpiration")
					.element("NoncurrentDays", String.valueOf(politica.retainSupersededDays()))
					.close("NoncurrentVersionExpiration");
			}
			xml.close("Rule");
		}
		return xml(HttpStatus.OK).body(xml.toString());
	}

	/**
	 * PutBucketLifecycleConfiguration: {@code PUT /{bucket}?lifecycle}.
	 *
	 * <p><b>Antes:</b> caía no {@code PutObject} e respondia
	 * {@code 400 InvalidRequest "Informe o bucket e a chave"}. O operador que tentava ajustar o prazo
	 * de expiração pelo protocolo S3 <b>não conseguia</b> — e se tivesse uma rota que respondesse
	 * sucesso, acreditaria ter mudado um prazo que o varredor segue aplicando do jeito antigo.</p>
	 *
	 * <p><b>Agora:</b> {@code <Expiration><Days>} grava em {@code expire_after_days} e
	 * {@code <NoncurrentVersionExpiration><NoncurrentDays>} em {@code retain_superseded_days} — a
	 * mesma linha que o varredor lê. O versionamento é preservado. Regra que este gateway não honra
	 * ({@code <Transition>}, {@code <AbortIncompleteMultipartUpload>}, {@code <Date>}) é
	 * {@code 400 InvalidRequest}: aceitar calado é o defeito que este ciclo fecha.</p>
	 */
	@RequestMapping(value = "/{bucket}", method = RequestMethod.PUT, params = "lifecycle")
	ResponseEntity<Void> putBucketLifecycle(@PathVariable String bucket, HttpServletRequest request)
			throws IOException {
		S3Credential credential = auth.authenticate(request, "PUT");
		S3GatewayAuth.requireBucket(credential, bucket);
		auth.requireBucketDoDono(credential, bucket);
		String texto = new String(body(request).readAllBytes(), StandardCharsets.UTF_8);
		for (String naoHonrada : List.of("Transition", "AbortIncompleteMultipartUpload", "NoncurrentVersionTransition")) {
			if (texto.contains("<" + naoHonrada + ">")) {
				throw s3Error(400, "InvalidRequest",
					"Este gateway nao aplica <" + naoHonrada + ">; a politica nao foi alterada.");
			}
		}
		// Por varredura do elemento, não por string literal: qualquer indentação (`\t`, 6 espaços,
		// `\r\n`) escapava da comparação byte-exata, `diasDoXml` voltava `null` e o `UPSERT` gravava
		// `null` por cima do prazo que o varredor segue aplicando — apagar em silêncio.
		for (String bloco : List.of("Expiration", "NoncurrentVersionExpiration", "NoncurrentVersionTransition")) {
			for (String trecho : trechosDe(texto, bloco)) {
				boolean temData = trecho.contains("<Date>");
				boolean temDias = trecho.contains("<Days>") || trecho.contains("<NoncurrentDays>");
				if (temData || !temDias) {
					throw s3Error(400, "InvalidRequest",
						"Prazo em <" + bloco + "> sem <Days> nao e suportado; a politica nao foi alterada.");
				}
			}
		}
		Integer dias = diasDoXml(texto, "Expiration", "Days");
		Integer diasNaoCorrente = diasDoXml(texto, "NoncurrentVersionExpiration", "NoncurrentDays");
		if (dias == null && diasNaoCorrente == null && !texto.contains("<Rule>")) {
			throw s3Error(400, "MalformedXML", "LifecycleConfiguration sem <Rule>.");
		}
		StorageBucketPolicy atual = versions.bucketPolicy(bucket);
		versions.putBucketPolicy(credential.ownerUserId(), bucket, atual.versioning(),
			diasNaoCorrente, dias);
		return ResponseEntity.ok().build();
	}

	/** O inteiro de {@code <Bloco><Campo>N</Campo></Bloco>} no XML, ou {@code null} se ausente. */
	private static Integer diasDoXml(String texto, String bloco, String campo) {
		for (String trecho : trechosDe(texto, bloco)) {
			String valor = entre(trecho, "<" + campo + ">", "</" + campo + ">");
			if (valor != null) {
				try {
					return Integer.parseInt(valor.trim());
				}
				catch (NumberFormatException naoENumero) {
					return null;
				}
			}
		}
		return null;
	}

}