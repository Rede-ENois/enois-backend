package com.socialcoisa.rede.network.adapters.in.web;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.socialcoisa.rede.network.application.StorageCatalogService;
import com.socialcoisa.rede.network.domain.ObjectMetadata;
import com.socialcoisa.rede.network.domain.StorageObject;
import com.socialcoisa.rede.shared.web.ApiException;

import jakarta.servlet.http.HttpServletRequest;

/**
 * O vocabulário comum das rotas do gateway S3: caminho, consulta, cabeçalhos de objeto, diagnóstico
 * de integralidade e tradução do erro interno para o código do S3.
 *
 * <p>Fica aqui — e não em um dos controllers — o que <b>mais de uma família de operação</b> precisa:
 * o PUT simples e o multipart leem o mesmo {@code Content-MD5}, o mesmo checksum e o mesmo
 * {@code x-amz-meta-*}; as rotas de objeto e as de bucket resolvem o caminho e a consulta do mesmo
 * jeito. Duplicar seria duas cópias que divergem no próximo ciclo.</p>
 */
final class S3GatewaySupport {

	/** Região lógica única: a rede não é particionada por região S3. Entra na assinatura como string. */
	static final String REGION = "enois-1";

	/** O prefixo da instalação. O SDK não o conhece; a assinatura é feita sobre o caminho S3. */
	static final String PREFIX = "/s3";

	/** O cabeçalho do S3 para copiar no servidor: CopyObject e UploadPartCopy existem. */
	static final String COPY_SOURCE = "x-amz-copy-source";

	/** O prefixo do metadado declarado pelo cliente no PUT; volta como cabeçalho no HEAD e no GET. */
	static final String META_PREFIX = "x-amz-meta-";

	/** O formato de instante da S3: sempre três casas decimais e sempre {@code Z}. */
	private static final DateTimeFormatter S3_INSTANT = DateTimeFormatter
		.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(java.time.ZoneOffset.UTC);

	/**
	 * Subrecursos do PUT que gravaria o XML deles no corpo do objeto. Lista e não {@code Set}: a
	 * mensagem cita <b>um</b> subrecurso, e com dois na mesma requisição ({@code ?tagging&acl}) a ordem
	 * de um {@code Set.of} não é contrato — a mesma requisição responderia uma coisa ou outra.
	 */
	private static final List<String> SUBRECURSOS_QUE_GRAVARIAM = List.of("tagging", "acl", "retention",
		"legal-hold", "object-lock");

	/**
	 * Subrecursos do {@code DELETE} de objeto que <b>apagariam a chave</b> sem fazer o que o cliente
	 * pediu.
	 *
	 * <p>{@code versionId} é a versão específica; os outros são as operações que o gateway não
	 * endereça e que o {@code PUT} já recusa (§4.21). Sem a guarda, o {@code DELETE} despachava pela
	 * rota e ignorava a consulta: quem pedia "apague as tags" ou "apague a versão 1" perdia o objeto
	 * inteiro — o mesmo defeito que o {@code DELETE} do bucket tinha com {@code ?cors} (§4.38).</p>
	 */
	private static final List<String> SUBRECURSOS_NAO_APAGAVEIS = List.of("versionId", "tagging", "acl",
		"retention", "legal-hold", "object-lock");

	/**
	 * Subrecursos de <b>leitura</b> do objeto que este gateway nao endereca.
	 *
	 * <p>{@code torrent} e {@code partNumber} so fazem sentido junto de operacoes que aqui nao
	 * existem. Sem a recusa, os dois serviam o corpo do arquivo — e a URL pre-assinada de
	 * {@code ?torrent} baixava o objeto.</p>
	 *
	 * <p>{@code versionId} <b>saiu</b> desta lista no §4.68: desde o versionamento a versao antiga
	 * existe, esta {@code STORED} e e servivel, e o {@code GET}/{@code HEAD} a serve.</p>
	 *
	 * <p>{@code response-content-*} fica de fora: entra na assinatura da URL pre-assinada (§4.28),
	 * entao adulterar e recusado, mas o gateway <b>nao</b> aplica o cabecalho (o
	 * {@code Content-Disposition} e o declarado no {@code PUT}).</p>
	 */
	private static final List<String> SUBRECURSOS_DE_LEITURA_NAO_ENDERECADOS = List.of("torrent", "partNumber");

	/**
	 * Subrecurso de <b>bucket</b> que e politica no S3 e aqui nao existe (a unica que age e a do
	 * varredor, {@code ?lifecycle}). Recusados no {@code DELETE}, onde sem a guarda viravam
	 * {@code DeleteBucket} — e num bucket vazio apagavam o bucket.
	 *
	 * <p>{@code acl} entra na lista: o {@code GET ?acl} existe (§4.32) e o {@code DELETE ?acl} caía
	 * no {@code DeleteBucket} — "apague a ACL" num bucket vazio apagava o bucket (ciclo 155).</p>
	 *
	 * <p>O mesmo furo valia para todo subrecurso que a rota RECONHECE por {@code params}: medido no
	 * head anterior, {@code DELETE /{bucket}?versioning}, {@code ?lifecycle}, {@code ?uploads},
	 * {@code ?versions} e {@code ?location} respondiam {@code 204} e o bucket não existia mais.
	 * {@code ?versioning} e {@code ?lifecycle} são os piores: o {@code PUT} do mesmo subrecurso
	 * <b>age</b> de verdade (grava a política), então o cliente que "desliga" o versionamento
	 * destruía o bucket. {@code ?uploads} e {@code ?versions} são listagens de leitura — quem
	 * tentasse "cancelar" ou "limpar" esvaziava o bucket.</p>
	 *
	 * <p>A lista tem de cobrir <b>todo</b> nome que a rota de bucket aceita em {@code params} e cujo
	 * {@code DELETE} não é uma operação própria; {@code S3GatewayTests} deriva os nomes dos
	 * mapeamentos e falha quando um novo aparece fora dela.</p>
	 */
	private static final List<String> SUBRECURSOS_DE_BUCKET_NAO_IMPLEMENTADOS = List.of("cors", "tagging",
		"policy", "website", "notification", "logging", "replication", "encryption", "accelerate",
		"requestPayment", "publicAccessBlock", "ownershipControls", "analytics", "intelligent-tiering",
		"metrics", "inventory", "object-lock", "acl", "location", "versioning", "lifecycle", "uploads",
		"versions");

	/** Os cabeçalhos de Server-Side Encryption que o gateway recusa (§4.48). */
	private static final List<String> CABECALHOS_DE_SSE = List.of("x-amz-server-side-encryption",
		"x-amz-server-side-encryption-customer-algorithm", "x-amz-server-side-encryption-aws-kms-key-id");

	/** Metadado de objeto declarado no upload que o catálogo não tem onde guardar (§4.51). */
	private static final List<String> METADADOS_DE_OBJETO_NAO_GUARDADOS = List.of("Expires",
		"Content-Language", "x-amz-website-redirect-location");

	/**
	 * O algoritmo de checksum que este gateway confere — o único que a sonda provou.
	 *
	 * <p>Os demais (CRC32, CRC32C, CRC64NVME, SHA-1) ficam de fora por enquanto: aceitá-los sem
	 * conferir seria sucesso silencioso para um digest que ninguém olhou (§4.46).</p>
	 */
	private static final String CHECKSUM_CONFERIDO = "sha256";

	private S3GatewaySupport() {
	}

	/**
	 * Recusa, antes de abrir o objeto, o subrecurso de leitura que nao e {@code GetObject}.
	 *
	 * <p>O {@code GET} do objeto nao olhava a consulta: {@code ?versionId=} pedia uma versao e
	 * recebia a corrente com {@code 200} — o SDK que acabou de listar versoes lia outro conteudo
	 * como sucesso. {@code ?torrent} e {@code ?partNumber} so tem sentido com operacoes que aqui
	 * nao existem.</p>
	 */
	static void recusarLeituraDeSubrecurso(HttpServletRequest request, String chaveDoObjeto) {
		for (String naoImplementado : SUBRECURSOS_DE_LEITURA_NAO_ENDERECADOS) {
			if (query(request).containsKey(naoImplementado)) {
				throw s3Error(501, "NotImplemented", "O subrecurso '" + naoImplementado
					+ "' nao e suportado; " + chaveDoObjeto + " nao foi lido.");
			}
		}
	}

	/**
	 * O {@code DELETE} de subrecurso no <b>bucket</b> nao e {@code DeleteBucket}.
	 *
	 * <p>{@code ?cors}, {@code ?tagging}, {@code ?policy}, {@code ?website} e os demais sao
	 * politicas do bucket no S3. Aqui a unica que age e a do varredor ({@code ?lifecycle}, §4.36).
	 * Sem a guarda, {@code DELETE /{bucket}?cors} entrava no {@code DeleteBucket}: com objeto vivo
	 * respondia {@code 409 BucketNotEmpty} (mentindo sobre o motivo) e num bucket vazio apagaria o
	 * bucket em resposta a "remova a CORS". A recusa e {@code 501}, como no {@code PUT} de
	 * subrecurso que gravaria (§4.21).</p>
	 */
	static void recusarSubrecursoNoBucket(HttpServletRequest request, String bucket) {
		for (String subrecurso : SUBRECURSOS_DE_BUCKET_NAO_IMPLEMENTADOS) {
			if (query(request).containsKey(subrecurso)) {
				throw s3Error(501, "NotImplemented", "O subrecurso de bucket '" + subrecurso
					+ "' nao e suportado; o bucket " + bucket + " nao foi alterado.");
			}
		}
	}

	/**
	 * Os cabeçalhos de SSE que o cliente pede e este gateway não aplica.
	 *
	 * <p><b>Antes:</b> eram ignorados. O {@code PUT} com {@code x-amz-server-side-encryption: AES256}
	 * — o que o SDK manda quando SSE está configurado — respondia {@code 200}, gravava em claro e não
	 * devolvia o cabeçalho nem no {@code HEAD}. O cliente ficava com a certeza de que a borda cifra o
	 * objeto; quem lê a cópia em disco vê o conteúdo.</p>
	 *
	 * <p><b>Agora:</b> {@code 501 NotImplemented} antes de abrir upload, como o subrecurso não
	 * implementado: a recusa diz qual cabeçalho e que nada foi gravado (§4.48). A cifra em repouso é
	 * do sistema de arquivos do nó, não de uma opção por requisição — aceitar o pedido seria prometer
	 * uma garantia que o gateway não cumpre.</p>
	 */
	static void recusarSseNaoAplicavel(HttpServletRequest request) {
		for (String cabecalho : CABECALHOS_DE_SSE) {
			if (request.getHeader(cabecalho) != null) {
				throw s3Error(501, "NotImplemented", "O cabecalho '" + cabecalho
					+ "' nao e suportado: este gateway nao cifra por requisicao, e o objeto nao foi gravado.");
			}
		}
	}

	/**
	 * {@code x-amz-storage-class} além de {@code STANDARD}, que é a única classe que o gateway faz.
	 *
	 * <p><b>Antes:</b> o cabeçalho era ignorado e todo {@code PUT} respondia {@code 200}. Quem manda
	 * {@code GLACIER} (o SDK de arquivamento) levava a certeza de que o objeto estava na classe fria,
	 * e o objeto estava em disco quente, servido na hora.</p>
	 *
	 * <p><b>Agora:</b> {@code 501 NotImplemented} nomeando a classe, antes de abrir upload — como o
	 * subrecurso não implementado (§4.21). Recusar diz onde o dado está; responder sucesso com outro
	 * rótulo seria a mentira que este gateway evita (§4.49).</p>
	 */
	static void recusarClasseDeArmazenamentoNaoImplementada(HttpServletRequest request) {
		String classe = request.getHeader("x-amz-storage-class");
		if (classe == null || classe.isBlank() || "STANDARD".equalsIgnoreCase(classe.trim())) {
			return;
		}
		throw s3Error(501, "NotImplemented", "A classe de armazenamento '" + classe.trim()
			+ "' nao e suportada: este gateway so guarda STANDARD, e o objeto nao foi gravado.");
	}

	/**
	 * Cabeçalhos de objeto que o cliente declara e que o gateway não guarda.
	 *
	 * <p><b>Antes:</b> {@code Expires}, {@code Content-Language} e
	 * {@code x-amz-website-redirect-location} eram aceitos com {@code 200} e descartados — não há
	 * coluna para eles, e o {@code HEAD}/{@code GET} não os devolviam. Quem manda {@code Expires}
	 * acredita que o objeto apaga sozinho; quem manda o redirecionamento acredita que o {@code GET}
	 * devolve um {@code 301}; quem manda o idioma espera a fonte certa no navegador. Nada disso
	 * acontecia, e a falta do eco não avisa quem não relê o {@code HEAD}.</p>
	 *
	 * <p><b>Agora:</b> {@code 501 NotImplemented} nomeando o cabeçalho, antes de abrir upload — no
	 * {@code PUT}, na cópia e no multipart (§4.51). Os que a §3 promete ({@code x-amz-meta-*},
	 * {@code Cache-Control}, {@code Content-Disposition}) continuam voltando.</p>
	 */
	static void recusarMetadadoDeObjetoNaoGuardado(HttpServletRequest request) {
		for (String cabecalho : METADADOS_DE_OBJETO_NAO_GUARDADOS) {
			if (request.getHeader(cabecalho) != null) {
				throw s3Error(501, "NotImplemented", "O cabecalho '" + cabecalho
					+ "' nao e suportado: este gateway nao guarda esse metadado, e o objeto nao foi gravado.");
			}
		}
	}

	/**
	 * Subrecurso da consulta que o gateway não implementa e que, sem esta guarda, seria gravado.
	 *
	 * <p><b>Antes:</b> o {@code PUT} era despachado pela chave da rota, sem olhar a consulta. Um
	 * {@code PUT ?tagging}, {@code ?acl}, {@code ?retention}, {@code ?legal-hold} ou {@code ?object-lock}
	 * abria um upload da chave, gravava o <b>XML daquela operação</b> como corpo, substituía o arquivo
	 * de verdade e respondia {@code 200} — que é o "sucesso" de várias operações do S3 que este gateway
	 * não implementa. O cliente via sucesso e o objeto ficava com o XML dentro.</p>
	 *
	 * <p><b>Agora:</b> {@code 501 NotImplemented} no XML do S3, devolvendo o subrecurso não suportado,
	 * e nada é gravado. A lista vizinha (ecoada em {@code 200} sem gravar) já fazia isso para
	 * {@code ?versioning}, {@code ?encryption}, {@code ?logging} e companhia; o que distingue os dois
	 * grupos é justamente o que acontece sem a guarda — ali, um corpo vazio confundido com objeto;
	 * aqui, o objeto sobrescrito.</p>
	 */
	static void recusarSubrecurso(HttpServletRequest request, String chaveDoObjeto) throws IOException {
		var pedidos = query(request).keySet();
		for (String naoImplementado : SUBRECURSOS_QUE_GRAVARIAM) {
			if (pedidos.contains(naoImplementado)) {
				// A recusa acontece antes de o corpo ser lido, e o corpo do `?tagging` é o XML da
				// etiqueta. Em conexão persistente, responder 501 com o corpo pendente faz o servidor
				// fechar a conexão no meio de um pedido; drenar (e descartar) deixa a próxima
				// requisição da mesma conexão chegar inteira. RFC 9110 §15.6.2.
				drenarCorpo(request);
				throw s3Error(501, "NotImplemented", "O subrecurso '" + naoImplementado + "' nao e suportado; "
					+ chaveDoObjeto + " nao foi alterado.");
			}
		}
	}

	/**
	 * Subrecurso que o {@code DELETE} de objeto não endereça: {@code 501} com a chave <b>intacta</b>.
	 *
	 * <p>A resposta é a mesma do {@code PUT} para os subrecursos que gravariam (§4.21). O
	 * {@code ?uploadId=} fica de fora: é o {@code AbortMultipartUpload}, outra operação.</p>
	 */
	static void recusarSubrecursoNaoApagavel(HttpServletRequest request, String chaveDoObjeto) {
		var pedidos = query(request).keySet();
		for (String naoApagavel : SUBRECURSOS_NAO_APAGAVEIS) {
			if (pedidos.contains(naoApagavel)) {
				throw s3Error(501, "NotImplemented", "O subrecurso '" + naoApagavel + "' nao e suportado; "
					+ chaveDoObjeto + " nao foi apagado.");
			}
		}
	}

	/** Lê e descarta o corpo já enviado, sem guardar. Sem corpo, não há nada a drenar. */
	static void drenarCorpo(HttpServletRequest request) throws IOException {
		try (InputStream corpo = request.getInputStream()) {
			corpo.transferTo(OutputStream.nullOutputStream());
		} catch (IOException recusado) {
			// O cliente pode já ter cortado o envio ao receber a recusa; a resposta é a mesma.
		}
	}

	/** Desfaz o escape XML dos nomes de chave que vieram no corpo (o SDK os escapa). */
	static String decodeXml(String valor) {
		return valor.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
			.replace("&apos;", "'").replace("&amp;", "&");
	}

	/**
	 * Lê {@code x-amz-meta-*}, {@code Cache-Control} e {@code Content-Disposition} do pedido.
	 *
	 * <p>O S3 trata o metadado como {@code x-amz-meta-<nome>} com o nome em minúsculas e sem o prefixo;
	 * é essa a forma que o HEAD devolve, e é o que o {@link ObjectMetadata} normaliza. O tipo de
	 * conteúdo é decidido pela coluna própria, então o {@code Content-Type} não entra aqui.</p>
	 */
	static StorageCatalogService.ClientHeaders clientHeaders(HttpServletRequest request) {
		Map<String, String> meta = new LinkedHashMap<>();
		for (java.util.Enumeration<String> nomes = request.getHeaderNames(); nomes != null && nomes.hasMoreElements();) {
			String nome = nomes.nextElement();
			if (nome != null && nome.toLowerCase(Locale.ROOT).startsWith(META_PREFIX)) {
				// `putIfAbsent`: cabeçalho repetido vale a primeira ocorrência, como no próprio contrato.
				meta.putIfAbsent(nome.substring(META_PREFIX.length()), request.getHeader(nome));
			}
		}
		ObjectMetadata metadata;
		try {
			metadata = ObjectMetadata.of(meta);
		}
		catch (IllegalArgumentException invalido) {
			throw s3Error(400, "InvalidArgument", invalido.getMessage());
		}
		return StorageCatalogService.clientHeaders(request.getHeader("Cache-Control"),
			request.getHeader("Content-Disposition"), metadata);
	}

	/**
	 * O {@code Content-MD5} da requisição, já decodificado — ou {@code null} se não veio.
	 *
	 * <p>É o cabeçalho clássico de integridade do S3: o cliente diz o MD5 do corpo e o servidor
	 * confere. Um valor que não é base64 de 16 bytes é {@code 400 InvalidDigest} <b>aqui</b>, antes de
	 * abrir upload — nada é criado. Ver {@link #exigirMd5Conferido} para a conferência do conteúdo.</p>
	 */
	static byte[] md5Declarado(HttpServletRequest request) {
		String declarado = request.getHeader("Content-MD5");
		if (declarado == null || declarado.isBlank()) {
			return null;
		}
		byte[] bytes;
		try {
			bytes = java.util.Base64.getDecoder().decode(declarado.trim());
		}
		catch (IllegalArgumentException naoEDigest) {
			throw s3Error(400, "InvalidDigest", "O Content-MD5 nao e base64 valido.");
		}
		if (bytes.length != 16) {
			throw s3Error(400, "InvalidDigest", "O Content-MD5 precisa ter 16 bytes (MD5 em base64).");
		}
		return bytes;
	}

	/**
	 * O {@code x-amz-checksum-<algoritmo>} da requisição, ou {@code null} se não veio.
	 *
	 * <p>Algoritmo fora do SHA-256 e valor que não é hexadecimal de 64 dígitos são {@code 400} aqui,
	 * antes de abrir upload. Maiúsculas são normalizadas, como no S3 (§4.46).</p>
	 */
	static CheckSumDeclarado checksumDeclarado(HttpServletRequest request) {
		String algoritmo = null;
		for (java.util.Enumeration<String> nomes = request.getHeaderNames(); nomes != null && nomes.hasMoreElements();) {
			String nome = nomes.nextElement();
			if (nome == null || !nome.toLowerCase(Locale.ROOT).startsWith("x-amz-checksum-")) {
				continue;
			}
			String qual = nome.substring("x-amz-checksum-".length()).toLowerCase(Locale.ROOT);
			if ("type".equals(qual)) {
				continue;
			}
			if (!CHECKSUM_CONFERIDO.equals(qual)) {
				throw s3Error(400, "NotImplemented",
					"O checksum '" + qual + "' nao e conferido por este gateway; use x-amz-checksum-sha256.");
			}
			algoritmo = qual;
		}
		if (algoritmo == null) {
			return null;
		}
		String valor = request.getHeader("x-amz-checksum-" + algoritmo);
		if (valor == null || !valor.trim().matches("[0-9a-fA-F]{64}")) {
			throw s3Error(400, "InvalidArgument",
				"x-amz-checksum-" + algoritmo + " precisa ser 64 digitos hexadecimais.");
		}
		return new CheckSumDeclarado(algoritmo, valor.trim().toLowerCase(Locale.ROOT));
	}

	/** O checksum declarado pelo cliente e a conferência contra os bytes recebidos. */
	record CheckSumDeclarado(String algoritmo, String esperado) {

		void conferir(byte[] corpo) {
			String calculado;
			try {
				calculado = java.util.HexFormat.of().formatHex(
					java.security.MessageDigest.getInstance("SHA-256").digest(corpo));
			}
			catch (java.security.NoSuchAlgorithmException semSha) {
				throw s3Error(500, "InternalError", "sha256 nao disponivel para conferir o checksum.");
			}
			if (!calculado.equals(esperado)) {
				// A mesma recusa do `Content-MD5`: o cliente pediu a conferência e ela falhou.
				throw s3Error(400, "BadDigest",
					"O x-amz-checksum-" + algoritmo + " declarado nao confere com o corpo recebido; "
						+ "o objeto nao foi gravado.");
			}
		}
	}

	/**
	 * Confere o {@code Content-MD5} contra os bytes recebidos.
	 *
	 * <p><b>Antes:</b> o cabeçalho era ignorado. Um {@code PUT} com o MD5 de outro corpo respondia
	 * {@code 200} e gravava o objeto, e o cliente que usa o MD5 para pegar corrupção no caminho
	 * (rede, proxy, retentativa) recebia "gravado" para um conteúdo que ele não mandou.</p>
	 *
	 * <p><b>Agora:</b> MD5 que não bate é {@code 400 BadDigest} <b>antes</b> da abertura — nada é
	 * criado nem substituído. O cliente que pede a conferência paga por ela: o corpo vai para memória
	 * nesta operação.</p>
	 */
	static void exigirMd5Conferido(byte[] corpo, byte[] esperado) {
		byte[] calculado;
		try {
			calculado = java.security.MessageDigest.getInstance("MD5").digest(corpo);
		}
		catch (java.security.NoSuchAlgorithmException semMd5) {
			throw s3Error(500, "InternalError", "MD5 nao disponivel para conferir o Content-MD5.");
		}
		if (!java.util.Arrays.equals(esperado, calculado)) {
			throw s3Error(400, "BadDigest",
				"O Content-MD5 declarado nao confere com o corpo recebido; o objeto nao foi gravado.");
		}
	}

	/**
	 * Query decodificada (o SigV4 recodifica para canonicalizar).
	 *
	 * <p>Quando a query string não vem crua — `mockMvc(...).param(...)` monta os parâmetros sem query
	 * string, e um container também pode consumir parâmetros do corpo de um POST de formulário — a
	 * fonte é o mapa de parâmetros, que é o que o usuário vê servido de qualquer jeito. Ignorar essa
	 * forma fazia o multipart "não existir" por um uploadId que estava na requisição.</p>
	 */
	static Map<String, String> query(HttpServletRequest request) {
		Map<String, String> out = new LinkedHashMap<>();
		String query = request.getQueryString();
		if (query == null || query.isBlank()) {
			for (Map.Entry<String, String[]> parametro : request.getParameterMap().entrySet()) {
				String[] valores = parametro.getValue();
				if (valores != null && valores.length > 0) {
					out.put(parametro.getKey(), valores[0]);
				}
			}
			return out;
		}
		for (String pair : query.split("&")) {
			int eq = pair.indexOf('=');
			String name = eq < 0 ? pair : pair.substring(0, eq);
			String value = eq < 0 ? "" : pair.substring(eq + 1);
			out.put(decode(name), decode(value));
		}
		return out;
	}

	private static String decode(String value) {
		try {
			return URLDecoder.decode(value, StandardCharsets.UTF_8);
		}
		catch (IllegalArgumentException invalido) {
			// percent-encoding quebrado: o valor fica como veio, e a assinatura provavelmente falha.
			return value;
		}
	}

	/**
	 * A chave do objeto é o caminho depois do bucket, <b>sem reinterpretar</b> {@code /}: uma chave S3
	 * pode ter barras e elas não são separadores de recurso.
	 */
	static String keyOf(HttpServletRequest request) {
		String path = s3Path(request);
		// tira a barra inicial e o primeiro segmento (o bucket)
		String semBarra = path.startsWith("/") ? path.substring(1) : path;
		int slash = semBarra.indexOf('/');
		if (slash < 0) {
			throw s3Error(400, "InvalidRequest", "Informe o bucket e a chave.");
		}
		return chaveDeclarada(semBarra.substring(slash + 1));
	}

	/**
	 * A chave como o cliente a declarou: o caminho da URI decodificado.
	 *
	 * <p><b>Antes:</b> a chave era gravada <b>como veio na URI</b>, percent-encoded:
	 * {@code PUT /b/café.txt} guardava {@code caf%C3%A9.txt} e a listagem devolvia essa string. O
	 * nome do objeto no S3 é o declarado — quem compara a {@code <Key>} com o nome local, monta URL
	 * a partir dela ou usa a chave numa cópia por cabeçalho apontava para outro objeto, e não havia
	 * como gravar {@code caf%C3%A9.txt} de propósito.</p>
	 *
	 * <p><b>Agora:</b> {@code %C3%A9} vira {@code é}, {@code %20} vira espaço e {@code +} continua
	 * {@code +} (em caminho, {@code +} não é espaço — diferente do formulário). {@code %25} vira o
	 * {@code %} literal, então a chave que já tem {@code %} é gravável. Percent-encoding inválido é
	 * recusa e a chave fica como veio (§4.52).</p>
	 */
	static String chaveDeclarada(String chaveDaUri) {
		if (chaveDaUri.indexOf('%') < 0) {
			return chaveDaUri;
		}
		try {
			return URLDecoder.decode(chaveDaUri.replace("+", "%2B"), StandardCharsets.UTF_8);
		}
		catch (IllegalArgumentException percentQuebrado) {
			// `%` solto ou hexadecimal inválido: a URI não é uma chave; responder como veio é a recusa.
			return chaveDaUri;
		}
	}

	/** O caminho como o protocolo S3 o vê: sem o context path e sem o prefixo `/s3` do gateway. */
	static String s3Path(HttpServletRequest request) {
		String path = request.getRequestURI();
		String context = request.getContextPath();
		if (context != null && !context.isEmpty() && path.startsWith(context)) {
			path = path.substring(context.length());
		}
		if (path.startsWith(PREFIX)) {
			path = path.substring(PREFIX.length());
		}
		return path.isEmpty() ? "/" : path;
	}

	static InputStream body(HttpServletRequest request) {
		try {
			return request.getInputStream();
		}
		catch (IOException falha) {
			throw new ApiException(400, "InvalidRequest", "Nao foi possivel ler o corpo.");
		}
	}

	/**
	 * O {@code LastModified} da listagem, no formato que a S3 manda: {@code yyyy-MM-dd'T'HH:mm:ss.SSS'Z'}.
	 *
	 * <p><b>Antes:</b> saía {@code String.valueOf(createdAt)}, isto é {@code Instant.toString()} — que
	 * <b>omite</b> a fração quando ela é zero ({@code ...T08:00:00Z}) e emite até <b>nove</b> casas quando
	 * não é ({@code ...T08:00:00.123456789Z}). Os dois são instantes válidos em Java, e é por isso que
	 * passaram: o SDK da AWS desserializa o campo com um formatter de milissegundos e recusa o documento
	 * inteiro — a listagem que abre no navegador falha no cliente.</p>
	 *
	 * <p>O milissegundo é truncado, não arredondado: {@code 999999} ns não pode virar o segundo seguinte
	 * e dar a um objeto a data de outro.</p>
	 */
	static String lastModified(StorageObject object) {
		Instant quando = object.updatedAt() != null ? object.updatedAt() : object.createdAt();
		return instanteS3(quando);
	}

	/** O instante da S3, com as três casas decimais que o SDK espera. */
	static String instanteS3(Instant quando) {
		return S3_INSTANT.format(quando);
	}

	/** Parâmetro numérico de consulta; ausente ou inválido vale o padrão. */
	static int inteiroOu(String valor, int padrao) {
		if (valor == null || valor.isBlank()) {
			return padrao;
		}
		try {
			return Integer.parseInt(valor.trim());
		}
		catch (NumberFormatException invalido) {
			return padrao;
		}
	}

	/** O inteiro de um parâmetro de paginação; ausente, ilegível ou negativo vale o teto (§4.64). */
	static int numeroDoParametro(String valor, int padrao) {
		if (valor == null || valor.isBlank()) {
			return padrao;
		}
		try {
			int n = Integer.parseInt(valor.trim());
			// `Math.min` já está no serviço; aqui o piso: zero e negativo viram o padrão.
			return n <= 0 ? padrao : n;
		}
		catch (NumberFormatException naoEhNumero) {
			return padrao;
		}
	}

	static ResponseEntity.BodyBuilder xml(HttpStatus status) {
		return ResponseEntity.status(status).header(HttpHeaders.CONTENT_TYPE, "application/xml; charset=utf-8");
	}

	/**
	 * A recusa de uma rota no <b>vocabulário do S3</b>.
	 *
	 * <p>O SDK não conhece {@code STORAGE_OWNER_QUOTA_EXCEEDED}: a cota tem de chegar como
	 * {@code 507 QuotaExceeded}, no XML de erro do protocolo. Sem esta tradução, a recusa saía como o
	 * JSON do Control Plane — {@code 507} que o cliente podia ler, mas não pelo código que ele trata.
	 * Como a leitura recusa dentro do serviço de conteúdo, a tradução tem de envolver a chamada.</p>
	 */
	static <T> T comVocabularioDoS3(java.util.function.Supplier<T> leitura) {
		try {
			return leitura.get();
		}
		catch (ApiException recusado) {
			throw noVocabularioDoS3(recusado);
		}
	}

	/**
	 * Um ponto só, para as rotas que gravam não divergirem: o {@code PUT} simples traduzia, o
	 * {@code UploadPart} não.
	 */
	static ApiException noVocabularioDoS3(ApiException recusado) {
		if (recusado.status() == 507 && "STORAGE_OWNER_QUOTA_EXCEEDED".equals(recusado.code())) {
			return s3Error(507, "QuotaExceeded", recusado.getMessage());
		}
		if (recusado.status() == 404 && "STORAGE_NOT_FOUND".equals(recusado.code())) {
			// O código do S3 para chave ausente é o que o SDK procura para distinguir "não existe"
			// de "sem permissão". O interno (`STORAGE_NOT_FOUND`) vazava para o cliente.
			return s3Error(404, "NoSuchKey", recusado.getMessage());
		}
		if ("STORAGE_PLACEMENT_MISSING".equals(recusado.code())) {
			// O catálogo diz que existe e não há cópia: para o cliente do S3 é um conflito
			// transitório do lado do servidor, não um erro de pedido — e ele sabe tentar de novo.
			return s3Error(409, "InternalError", "O objeto esta confirmado no catalogo mas sem copia"
				+ " registrada em no nenhum; tente de novo.");
		}
		if ("STORAGE_REPLICA_ELSEWHERE".equals(recusado.code())) {
			// A cópia existe, mas em outro nó: é o caso "tenta de novo em instantes" do S3. O XML do
			// `SlowDown` é o `ClientException` literal que o `S3Exception.retryable` do SDK repete; o
			// `409` do control plane (que usa o digest para designar o nó) não serve ao cliente do S3 —
			// e, sem esta tradução, ele saía como JSON do Énóis. O `Retry-After` diz quando voltar.
			return s3Error(503, "SlowDown", "A copia deste objeto esta em outro no; tente de novo.")
				.withRetryAfter(1);
		}
		// Qualquer outra recusa que nasceu nos serviços do Storage vira XML: o código interno do
		// Énóis é legível o bastante (`NoSuchUpload`, `InvalidArgument`, `MalformedXML`, `InvalidPart`
		// são os do S3) e o `Code` é o que o SDK lê. Antes, só os dois casos acima eram traduzidos e
		// o resto saía como JSON do Control Plane — corpo que o SDK não sabe deserializar.
		//
		// A validação de nome de bucket (§4.55) é exceção à regra de repassar o código interno: o
		// `STORAGE_BUCKET_INVALID` do Énóis não é código do S3, e o SDK que procura `InvalidBucketName`
		// para mostrar a mensagem certa não o reconhece. A mensagem (que diz qual regra violou) vai
		// inteira.
		ApiException traduzida = "STORAGE_BUCKET_INVALID".equals(recusado.code())
			? s3Error(recusado.status(), "InvalidBucketName", recusado.getMessage())
			: s3Error(recusado.status(), recusado.code(), recusado.getMessage());
		if (recusado.etag() != null && !recusado.etag().isBlank()) {
			traduzida = traduzida.withEtag(recusado.etag());
		}
		return traduzida;
	}

	static ApiException s3Error(int status, String code, String message) {
		// O corpo XML é montado pelo handler de exceção do módulo; aqui só o código e a mensagem
		// importam. O código S3 (AccessDenied, SignatureDoesNotMatch) é diferente do código interno
		// do Énóis, e é o que o SDK lê.
		return new S3ApiException(status, code, message);
	}

	/** XML de erro no formato do S3 — o formato que o SDK interpreta. Todo valor passa pelo builder. */
	static String errorXml(String code, String message, String resource) {
		return new S3Xml().open("Error").element("Code", code).element("Message", message)
			.element("Resource", resource == null ? "" : resource)
			.element("RequestId", java.util.UUID.randomUUID().toString()).close("Error").toString();
	}

}