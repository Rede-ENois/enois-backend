package com.socialcoisa.rede.network.adapters.in.web;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.socialcoisa.rede.network.application.StorageCatalogService;
import com.socialcoisa.rede.network.application.StorageMultipartService;
import com.socialcoisa.rede.network.application.port.out.StorageCatalogRepository;
import com.socialcoisa.rede.network.domain.S3Credential;
import com.socialcoisa.rede.network.domain.StorageObject;
import com.socialcoisa.rede.network.domain.StorageObjectState;
import com.socialcoisa.rede.shared.web.ApiException;

import jakarta.servlet.http.HttpServletRequest;

import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.clientHeaders;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.instanteS3;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.lastModified;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.noVocabularioDoS3;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.s3Error;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.xml;

/**
 * As duas cópias que não trafegam os bytes pelo cliente: o {@code CopyObject} ({@code PUT} com
 * {@code x-amz-copy-source}) e o {@code UploadPartCopy} (a parte de um upload em aberto vinda de um
 * intervalo da origem).
 *
 * <p>As duas compartilham a origem, as pré-condições e a gravação pelo mesmo {@code finishUpload} —
 * um lugar só é o que impede a régua de donagem divergir entre elas.</p>
 */
final class S3ObjectCopy {

	private final StorageCatalogRepository catalog;
	private final StorageCatalogService storage;
	private final S3GatewayAuth auth;

	S3ObjectCopy(StorageCatalogRepository catalog, StorageCatalogService storage, S3GatewayAuth auth) {
		this.catalog = catalog;
		this.storage = storage;
		this.auth = auth;
	}

	/**
	 * CopyObject: {@code PUT /{bucket}/{key}} com {@code x-amz-copy-source} copia os bytes da origem
	 * para o destino <b>sem o cliente enviar o arquivo</b>.
	 *
	 * <p><b>Antes:</b> o cabeçalho era recusado com {@code 501 NotImplemented} — a operação não existia.
	 * {@code aws s3 cp --recursive} e {@code rclone copy} usam a cópia no servidor para não baixar e
	 * reenviar cada arquivo; sem ela, um cliente que não cai para o caminho lento (baixar e mandar de
	 * novo) falha no item, e o que cai gasta a banda duas vezes.</p>
	 *
	 * <p><b>Agora:</b> a origem é lida pelo mesmo caminho de download ({@code readBody}, que só entrega
	 * o que o catálogo tem como servível e confere a réplica 0) e atravessa o mesmo
	 * {@code finishUpload} do PUT. Nada é carregado em memória: o corpo vai do disco de origem ao
	 * temporário da gravação em blocos de 64 KiB. O destino é um objeto novo do mesmo dono da
	 * credencial; o ETag devolvido é o sha-256 do que foi escrito, não o da origem — se os dois
	 * divergirem, o que vale é o que está no disco.</p>
	 *
	 * <p><b>Cabeçalhos:</b> {@code x-amz-metadata-directive} aceita {@code COPY} (padrão: content-type,
	 * metadado, Cache-Control e Content-Disposition da origem) e {@code REPLACE} (o que veio nesta
	 * requisição). {@code x-amz-copy-source-if-match} e {@code -if-none-match} são conferidos contra o
	 * ETag da origem; as condições por data respondem {@code 501} em vez de serem ignoradas — uma
	 * condição aceita e não aplicada é uma resposta errada com cara de certa. {@code versionId} fica
	 * de fora: a versão corrente é a única que o gateway endereça.</p>
	 *
	 * <p><b>Semântica herdada do PUT:</b> copiar para uma chave que já tem cópia confirmada responde
	 * {@code 409 ObjectAlreadyStored} (o gateway não sobrescreve; um bucket versionado cria a versão
	 * nova, como no PUT) e copiar um objeto sobre ele mesmo responde {@code 400 InvalidRequest}.</p>
	 */
	ResponseEntity<?> copiar(S3Credential credential, String bucket, String key,
			String cabecalhoDaOrigem, HttpServletRequest request) {
		// O `x-amz-copy-source-range` é do UploadPartCopy; no CopyObject o S3 não o aceita. Antes ele
		// caía no vazio e a cópia gravava a origem INTEIRA com 200 — quem pedia 5 bytes recebia 10.
		if (request.getHeader("x-amz-copy-source-range") != null) {
			throw s3Error(400, "InvalidArgument",
				"x-amz-copy-source-range nao vale no CopyObject; use UploadPartCopy (PUT com partNumber e uploadId).");
		}
		OrigemDaCopia origem = origemDaCopia(cabecalhoDaOrigem);
		StorageObject fonte = origemServivel(credential, origem);
		S3ObjectDiagnostics.exigirPrecondicoesDaCopia(request, fonte);

		boolean mesmoObjeto = origem.bucket().equals(bucket)
			&& (origem.key().equals(key) || origem.chaveBruta().equals(key));
		if (mesmoObjeto) {
			throw s3Error(400, "InvalidRequest",
				"Copiar um objeto sobre ele mesmo nao e suportado; use PUT para trocar o conteudo.");
		}
		// A donagem do destino é conferida ANTES da abertura: uma cópia para bucket de outra conta não
		// chega a reservar chave. O PUT precisa gravar primeiro (um bucket novo nasce do primeiro
		// objeto); a cópia já sabe que o destino existe e de quem é.
		if (!auth.bucketSemDono(bucket, credential.ownerUserId())) {
			throw s3Error(403, "AccessDenied", "Este bucket nao e do dono da credencial.");
		}

		boolean substituirMetadado = diretivaDeMetadadoSubstitui(request);
		StorageCatalogService.ClientHeaders cabecalhos = substituirMetadado ? clientHeaders(request)
			: new StorageCatalogService.ClientHeaders(fonte.metadata(), fonte.cacheControl(),
				fonte.contentDisposition());
		// O tipo do destino é o da origem no COPY e o declarado na requisição no REPLACE. O
		// `beginUpload` é quem grava o content-type; `saveClientHeaders` não o carrega.
		String tipoDoDestino = substituirMetadado ? request.getContentType() : fonte.contentType();
		StorageObject antes = catalog.find(bucket, key).orElse(null);
		StorageObject pending;
		try {
			pending = storage.beginUpload(credential.ownerUserId(), bucket, key, tipoDoDestino);
		}
		catch (ApiException recusado) {
			throw noVocabularioDoS3(recusado);
		}
		boolean iaCriar = antes == null || !antes.id().equals(pending.id());
		if (!iaCriar && antes.state() != StorageObjectState.PENDING) {
			// A recusa vem antes de `saveClientHeaders`: reescrever metadado de um objeto confirmado
			// que a resposta diz não ter sido tocado deixaria o catálogo mentindo sobre o conteúdo.
			throw s3Error(409, "ObjectAlreadyStored",
				"A chave ja tem copia confirmada; use outro nome de chave.");
		}
		StorageCatalogService.ClientHeaders cabecalhosDeAntes = pending.id().equals(antes == null ? null : antes.id())
			? storage.declaredHeaders(antes) : StorageCatalogService.ClientHeaders.NONE;
		storage.saveClientHeaders(pending, cabecalhos);
		StorageObject stored;
		try (InputStream corpoDaOrigem = storage.readBody(fonte.id())) {
			stored = storage.finishUploadPermitindoVazio(pending.id(), corpoDaOrigem, credential.ownerUserId());
		}
		catch (ApiException recusado) {
			throw noVocabularioDoS3(recusado);
		}
		catch (IOException fechou) {
			throw s3Error(500, "InternalError", "A origem nao pode ser lida para a copia.");
		}
		if (!auth.bucketSemDono(bucket, credential.ownerUserId())) {
			// Corrida: o bucket passou a ter objeto de outra conta entre a conferência e a gravação.
			desfazer(stored, antes, cabecalhosDeAntes);
			throw s3Error(403, "AccessDenied", "Este bucket nao e do dono da credencial.");
		}
		storage.soltarBackup(stored.id());
		S3Xml xml = new S3Xml();
		xml.root("CopyObjectResult").element("ETag", "\"" + stored.sha256() + "\"")
			.element("LastModified", lastModified(stored));
		return xml(HttpStatus.OK).eTag("\"" + stored.sha256() + "\"").body(xml.toString());
	}

	/**
	 * UploadPartCopy: {@code PUT ?partNumber=&uploadId=} com {@code x-amz-copy-source} copia um
	 * <b>intervalo</b> da origem para dentro do upload aberto.
	 *
	 * <p><b>Antes:</b> a parte com o cabeçalho respondia {@code 501}; copiar um arquivo grande em
	 * partes (o caminho de {@code rclone} e do {@code aws s3 cp} acima de 8 MB) não existia.</p>
	 *
	 * <p><b>Agora:</b> {@code x-amz-copy-source-range: bytes=primeiro-ultimo} (inclusive, base zero)
	 * recorta a origem; sem o cabeçalho, a parte é o objeto inteiro. O recorte é lido pelo mesmo
	 * {@code readBody} do download e entra pelo mesmo {@code receivePart} do envio direto — cota,
	 * digest, temporário e substituição de parte reenviada são os mesmos. A conclusão continua
	 * aplicando o mínimo de 5 MiB às partes intermediárias. A resposta é o {@code CopyPartResult} do
	 * S3, com o ETag do que foi gravado.</p>
	 */
	ResponseEntity<?> copiarParte(S3Credential credential, StorageMultipartService.Upload upload, int numero,
			String cabecalhoDaOrigem, HttpServletRequest request, StorageMultipartService multipart,
			java.time.Clock clock) {
		OrigemDaCopia origem = origemDaCopia(cabecalhoDaOrigem);
		StorageObject fonte = origemServivel(credential, origem);
		S3ObjectDiagnostics.exigirPrecondicoesDaCopia(request, fonte);
		long inicio = 0;
		long tamanho = fonte.bytes();
		String faixa = request.getHeader("x-amz-copy-source-range");
		if (faixa != null && !faixa.isBlank()) {
			long[] intervalo = intervaloDaCopia(faixa, fonte.bytes());
			inicio = intervalo[0];
			tamanho = intervalo[1];
		}
		StorageMultipartService.Part parte;
		try (InputStream corpo = storage.readBody(fonte.id())) {
			corpo.skipNBytes(inicio);
			// O tamanho vai como `anunciado`: a cota recusa a parte antes de qualquer byte, como no
			// envio direto com Content-Length.
			parte = multipart.receivePart(upload, numero, limite(corpo, tamanho), tamanho);
		}
		catch (ApiException recusado) {
			throw noVocabularioDoS3(recusado);
		}
		catch (IOException falhou) {
			throw s3Error(500, "InternalError", "A origem nao pode ser lida para a copia da parte.");
		}
		S3Xml xml = new S3Xml();
		xml.root("CopyPartResult").element("ETag", "\"" + parte.sha256() + "\"")
			.element("LastModified", instanteS3(clock.instant()));
		return xml(HttpStatus.OK).body(xml.toString());
	}

	/**
	 * A origem de uma cópia: do dono da credencial, dentro do escopo e servível.
	 *
	 * <p>É a mesma régua do {@code CopyObject} e do {@code UploadPartCopy} — um lugar só para as duas
	 * operações. `bucketsOf` só conhece bucket que já tem objeto vivo; um bucket vazio (inclusive o
	 * que ainda não existe) não tem dono, e a resposta certa para a origem ausente é 404, não 403.</p>
	 */
	private StorageObject origemServivel(S3Credential credential, OrigemDaCopia origem) {
		// O escopo da credencial vale para a origem também: ler de um bucket fora do escopo não é
		// uma operação que a credencial autoriza, ainda que o dono seja o mesmo.
		S3GatewayAuth.requireBucket(credential, origem.bucket());
		boolean bucketDaOrigemEhNossa = catalog.bucketsOf(credential.ownerUserId()).contains(origem.bucket())
			|| auth.bucketSemDono(origem.bucket(), credential.ownerUserId());
		if (!bucketDaOrigemEhNossa) {
			throw s3Error(403, "AccessDenied", "O bucket de origem nao e do dono da credencial.");
		}
		StorageObject fonte;
		try {
			fonte = storage.requireDownloadable(origem.bucket(), origem.key(), "GET");
		}
		catch (ApiException naoAchou) {
			// Duas formas de chave convivem na instalação: o caminho do PUT guarda o que veio na URI
			// (percent-encoded) e um cliente pode mandar a chave já decodificada no cabeçalho. Tentar
			// as duas é o que faz a cópia encontrar o objeto nas duas.
			if (origem.key().equals(origem.chaveBruta())) {
				throw noVocabularioDoS3(naoAchou);
			}
			try {
				fonte = storage.requireDownloadable(origem.bucket(), origem.chaveBruta(), "GET");
			}
			catch (ApiException tambemNaoAchou) {
				throw noVocabularioDoS3(tambemNaoAchou);
			}
		}
		if (!credential.ownerUserId().equals(fonte.createdBy())) {
			// A donagem do bucket pode ter mudado entre a lista e a leitura; o objeto é a verdade.
			throw s3Error(403, "AccessDenied", "O objeto de origem nao e do dono da credencial.");
		}
		return fonte;
	}

	/** A origem de uma cópia, com a chave como veio e a chave decodificada. */
	record OrigemDaCopia(String bucket, String key, String chaveBruta) {
	}

	/**
	 * {@code x-amz-copy-source} é um <b>caminho</b>: {@code /bucket/chave}, com percent-encoding.
	 *
	 * <p>{@code +} não vira espaço — essa regra é de query string. O SDK manda {@code %2B} para uma
	 * chave com mais, mas um {@code +} literal também é uma chave com mais; tratar os dois como espaço
	 * faria a cópia procurar um objeto que não existe.</p>
	 */
	private static OrigemDaCopia origemDaCopia(String cabecalho) {
		String valor = cabecalho.trim();
		if (valor.startsWith("/")) {
			valor = valor.substring(1);
		}
		if (valor.indexOf('?') >= 0) {
			// A origem de uma cópia é a corrente: copiar a partir de uma versão específica não entra por aqui.
			throw s3Error(501, "NotImplemented",
				"Copiar uma versao especifica (versionId) nao e suportado.");
		}
		int barra = valor.indexOf('/');
		if (barra <= 0 || barra == valor.length() - 1) {
			throw s3Error(400, "InvalidArgument", "x-amz-copy-source precisa ser /bucket/chave.");
		}
		String bruta = valor.substring(barra + 1);
		return new OrigemDaCopia(decodificaCaminho(valor.substring(0, barra)), decodificaCaminho(bruta), bruta);
	}

	private static String decodificaCaminho(String valor) {
		try {
			// `%2B` é o mais; `+` literal também. Trocar o literal por `%2B` antes de decodificar
			// preserva os dois e ainda aceita `%20` para espaço.
			return java.net.URLDecoder.decode(valor.replace("+", "%2B"), StandardCharsets.UTF_8);
		}
		catch (IllegalArgumentException invalido) {
			throw s3Error(400, "InvalidArgument", "x-amz-copy-source tem percent-encoding invalido.");
		}
	}

	/** {@code COPY} (padrão) mantém o metadado da origem; {@code REPLACE} usa o da requisição. */
	private static boolean diretivaDeMetadadoSubstitui(HttpServletRequest request) {
		String diretiva = request.getHeader("x-amz-metadata-directive");
		if (diretiva == null || diretiva.isBlank()) {
			return false;
		}
		if ("REPLACE".equalsIgnoreCase(diretiva.trim())) {
			return true;
		}
		if ("COPY".equalsIgnoreCase(diretiva.trim())) {
			return false;
		}
		throw s3Error(400, "InvalidArgument", "x-amz-metadata-directive aceita COPY ou REPLACE.");
	}

	/**
	 * Desfaz uma gravação de cópia recusada por donagem, pelo mesmo critério do PUT.
	 *
	 * <p>Só a linha que ainda não tinha corpo é removida; o que existia antes volta inteiro pelo
	 * serviço, que guarda o corpo de antes e o devolve ao disco.</p>
	 */
	private void desfazer(StorageObject stored, StorageObject antes,
			StorageCatalogService.ClientHeaders antesDeclarados) {
		if (antes != null && (antes.bytes() != null || antes.state() != StorageObjectState.PENDING)) {
			storage.restorePending(stored.id(), antes.contentType(), antes.bytes(), antes.sha256(),
				antesDeclarados.metadata(), antesDeclarados.cacheControl(), antesDeclarados.contentDisposition(),
				antes.expiresAt());
			return;
		}
		catalog.discardPending(stored.id());
	}

	/**
	 * {@code bytes=primeiro-ultimo}, inclusive, base zero. Fora do objeto, invertido ou malformado é
	 * {@code 400 InvalidArgument}: copiar um intervalo que não existe gravaria uma parte que o cliente
	 * não pediu.
	 */
	private static long[] intervaloDaCopia(String cabecalho, long tamanhoDaOrigem) {
		String valor = cabecalho.trim();
		if (!valor.startsWith("bytes=")) {
			throw s3Error(400, "InvalidArgument",
				"x-amz-copy-source-range precisa ser bytes=primeiro-ultimo.");
		}
		String[] limites = valor.substring("bytes=".length()).split("-", -1);
		if (limites.length != 2 || limites[0].isBlank() || limites[1].isBlank()) {
			throw s3Error(400, "InvalidArgument",
				"x-amz-copy-source-range precisa ser bytes=primeiro-ultimo.");
		}
		long primeiro;
		long ultimo;
		try {
			primeiro = Long.parseLong(limites[0].trim());
			ultimo = Long.parseLong(limites[1].trim());
		}
		catch (NumberFormatException invalido) {
			throw s3Error(400, "InvalidArgument", "x-amz-copy-source-range tem numero invalido.");
		}
		if (primeiro < 0 || ultimo < primeiro || ultimo >= tamanhoDaOrigem) {
			throw s3Error(400, "InvalidArgument",
				"O intervalo pedido nao cabe na origem de " + tamanhoDaOrigem + " bytes.");
		}
		return new long[] { primeiro, ultimo - primeiro + 1 };
	}

	/** Um fluxo que entrega no máximo {@code tamanho} bytes do fluxo da origem. */
	private static InputStream limite(InputStream origem, long tamanho) {
		return new InputStream() {

			private long entregues;

			@Override
			public int read() throws IOException {
				if (entregues >= tamanho) {
					return -1;
				}
				int lido = origem.read();
				if (lido >= 0) {
					entregues++;
				}
				return lido;
			}

			@Override
			public int read(byte[] destino, int inicio, int quantidade) throws IOException {
				if (entregues >= tamanho) {
					return -1;
				}
				int lido = origem.read(destino, inicio, (int) Math.min(quantidade, tamanho - entregues));
				if (lido > 0) {
					entregues += lido;
				}
				return lido;
			}

			@Override
			public void close() throws IOException {
				origem.close();
			}
		};
	}

}