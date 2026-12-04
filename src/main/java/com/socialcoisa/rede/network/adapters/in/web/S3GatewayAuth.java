package com.socialcoisa.rede.network.adapters.in.web;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.HttpHeaders;

import com.socialcoisa.rede.network.application.SigV4Verifier;
import com.socialcoisa.rede.network.application.port.out.S3CredentialRepository;
import com.socialcoisa.rede.network.application.port.out.StorageCatalogRepository;
import com.socialcoisa.rede.network.domain.S3Credential;
import com.socialcoisa.rede.shared.security.IpRateLimiter;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

import jakarta.servlet.http.HttpServletRequest;

import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.PREFIX;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.REGION;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.query;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.s3Error;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.s3Path;

/**
 * Quem é o dono do pedido e o que ele pode fazer: assinatura SigV4 (cabeçalho e URL pré-assinada),
 * orçamento de tentativa, escopo da credencial e donagem do bucket.
 *
 * <p>Fica fora dos controllers porque <b>todas as rotas</b> perguntam a mesma coisa antes de tocar
 * no catálogo; espalhar a conferência é o que deixa uma rota nova sem ela. A assinatura e o escopo
 * valem igual para ler objeto, apagar bucket e responder {@code OPTIONS}.</p>
 */
final class S3GatewayAuth {

	private final S3CredentialRepository credentials;
	private final StorageCatalogRepository catalog;
	private final CurrentUserResolver currentUserResolver;
	/** Teto de assinatura errada por Access Key — a Access Key é pública, o segredo não. */
	private final IpRateLimiter tentativas;
	private final Clock clock;

	S3GatewayAuth(S3CredentialRepository credentials, StorageCatalogRepository catalog,
			CurrentUserResolver currentUserResolver, IpRateLimiter tentativas, Clock clock) {
		this.credentials = credentials;
		this.catalog = catalog;
		this.currentUserResolver = currentUserResolver;
		this.tentativas = tentativas;
		this.clock = clock;
	}

	CurrentUserResolver currentUserResolver() {
		return currentUserResolver;
	}

	/**
	 * Autentica a requisição e confere a operação da credencial.
	 *
	 * <p><b>A recusa é 403 com XML de erro do S3</b>: um SDK que recebe texto simples não reconhece o
	 * erro e mostra "erro desconhecido" ao usuário final.</p>
	 */
	S3Credential authenticate(HttpServletRequest request, String operation) {
		String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
		SigV4Verifier.Parsed parsed = SigV4Verifier.parseAuthorization(authorization);
		if (parsed == null) {
			// Sem cabeçalho: pode ser uma URL pré-assinada (`X-Amz-Signature` na query). É a única
			// forma de um navegador — que não tem o segredo — ler ou gravar um objeto.
			S3Credential presigned = authenticatePresigned(request, operation);
			if (presigned != null) {
				return presigned;
			}
			throw s3Error(403, "AccessDenied", "Assinatura AWS SigV4 ausente.");
		}
		// O escopo do SigV4 diz PARA O QUÊ o cliente assinou. Antes ele era lido e usado no cálculo sem
		// ser conferido, então uma assinatura para `ec2` em qualquer região lia o objeto (§4.56).
		exigirEscopo(parsed);
		exigirOrcamento(parsed.accessKey());
		S3Credential credential = credentials.findByAccessKey(parsed.accessKey())
			.filter(c -> c.revokedAt() == null)
			.orElseThrow(() -> {
				contaFalha(parsed.accessKey());
				return s3Error(403, "InvalidAccessKeyId", "A credencial nao existe ou foi revogada.");
			});
		String secret = credentials.secretFor(credential.id());
		if (secret == null) {
			// Lacuna declarada: o SigV4 exige o segredo em claro para recalcular o HMAC.
			throw s3Error(403, "SignatureDoesNotMatch",
				"Credencial sem segredo guardado nao pode assinar; gere uma nova.");
		}
		// A URI canônica é a que o SDK assinou: `/bucket/key`, sem o prefixo do gateway (`/s3`). O
		// prefixo é da nossa instalação, não do protocolo S3 — cliente e servidor têm de calcular com
		// o mesmo texto, e o texto do protocolo é o caminho depois do endpoint.
		var signed = new SigV4Verifier.Request(request.getMethod(), s3Path(request),
			query(request), signedHeaders(request, parsed.signedHeaders()), header(request, "x-amz-content-sha256"));
		if (!SigV4Verifier.verify(signed, parsed, secret, clock.instant())) {
			contaFalha(parsed.accessKey());
			throw s3Error(403, "SignatureDoesNotMatch", "A assinatura nao confere.");
		}
		if (!credential.allows(operation)) {
			throw s3Error(403, "AccessDenied", "A credencial nao permite " + operation + ".");
		}
		exigirDonoEsperado(request, credential);
		exigirRitmo(credential.accessKey());
		return credential;
	}

	/**
	 * Autentica uma <b>URL pré-assinada</b> (brief §11) e devolve a credencial, ou {@code null} quando a
	 * requisição não carrega {@code X-Amz-Signature}.
	 *
	 * <p>O escopo é o da credencial, como no cabeçalho: uma URL de {@code GET} não concede {@code PUT}.
	 * A URL reduz o que o portador pode fazer, nunca amplia — quem gera escolhe o verbo, e o verbo
	 * declarado não é o verbo da URL: ele é o que o cliente usar, e o escopo da credencial manda.</p>
	 */
	private S3Credential authenticatePresigned(HttpServletRequest request, String operation) {
		// O cliente assinou o `Host` que ELE viu; o do servidor pode trazer o prefixo da instalação.
		// Normalizar aqui é o que faz a assinatura do emissor e a do portador coincidirem.
		String host = header(request, "host");
		String hostAssinado = host.endsWith(PREFIX) ? host.substring(0, host.length() - PREFIX.length()) : host;
		var presigned = SigV4Verifier.parsePresigned(
			new SigV4Verifier.Request(request.getMethod(), s3Path(request), query(request),
				Map.of("host", hostAssinado), null),
			clock.instant());
		if (presigned == null) {
			return null;
		}
		// O escopo da URL é conferido como o do cabeçalho (§4.56): uma URL assinada para `ec2` não
		// pode abrir o objeto só porque o segredo é o mesmo.
		exigirEscopo(presigned.parsed());
		exigirOrcamento(presigned.parsed().accessKey());
		S3Credential credential = credentials.findByAccessKey(presigned.parsed().accessKey())
			.filter(c -> c.revokedAt() == null)
			.orElseThrow(() -> {
				contaFalha(presigned.parsed().accessKey());
				return s3Error(403, "InvalidAccessKeyId", "A credencial da URL nao existe ou foi revogada.");
			});
		String secret = credentials.secretFor(credential.id());
		if (secret == null) {
			throw s3Error(403, "SignatureDoesNotMatch",
				"Credencial sem segredo guardado nao pode assinar; gere uma nova.");
		}
		if (!SigV4Verifier.verifyPresigned(presigned, secret, clock.instant())) {
			contaFalha(presigned.parsed().accessKey());
			// Um só código para URL expirada e assinatura errada, como na AWS quando o prazo passou:
			// dizer qual dos dois é ajudaria a descobrir o segredo, e o cliente resolve os dois do
			// mesmo jeito — pedindo outra URL.
			throw s3Error(403, "AccessDenied",
				"A URL pre-assinada expirou"
					+ (presigned.expiraEm().isBefore(clock.instant()) ? " (validade vencida)" : "")
					+ " ou a assinatura nao confere.");
		}
		if (!credential.allows(operation)) {
			throw s3Error(403, "AccessDenied", "A credencial da URL nao permite " + operation + ".");
		}
		// Mesma conta da assinatura por cabeçalho: a URL é a credencial, e portador de link também
		// consome o Control Plane.
		exigirDonoEsperado(request, credential);
		exigirRitmo(credential.accessKey());
		return credential;
	}

	/**
	 * {@code x-amz-expected-bucket-owner}: o cliente diz de quem ele acha que é o bucket.
	 *
	 * <p>Existe para o caso em que duas contas têm bucket com o mesmo nome — o SDK manda o dono que
	 * espera e o S3 recusa se o bucket for de outro. Sem isto, o {@code PUT} para um bucket novo (que
	 * nasce do primeiro objeto, sem dono ainda) grava na conta de quem chega primeiro, e o
	 * {@code --expected-bucket-owner} do {@code aws s3api} não protege nada. A conferência é a
	 * <b>última</b> do {@code authenticate}: antes dela, a assinatura e o escopo da credencial já
	 * foram provados, então a resposta não revela nada a quem não assinou.</p>
	 */
	private void exigirDonoEsperado(HttpServletRequest request, S3Credential credential) {
		String esperado = request.getHeader("x-amz-expected-bucket-owner");
		if (esperado == null || esperado.isBlank()) {
			return;
		}
		if (!esperado.trim().equals(credential.ownerUserId())) {
			throw s3Error(403, "AccessDenied",
				"O bucket esperado nao e do dono da credencial (x-amz-expected-bucket-owner).");
		}
	}

	/**
	 * Teto de requisição <b>válida</b> por credencial (brief §3.3, "controle de acesso").
	 *
	 * <p>Diferente de {@link #exigirOrcamento}, que só soma assinatura que falhou: aqui entra a
	 * requisição de quem provou o segredo. O que se limita não é a segurança da credencial, é o quanto
	 * uma credencial consome do Control Plane — todo upload e download do gateway passa por este
	 * processo, e um cliente em laço (ou a credencial vazada) ocupa a instalação inteira. Como o
	 * balde é da Access Key, trocar de IP não zera a conta, que é o que um limitador por IP deixaria
	 * passar.</p>
	 */
	private void exigirRitmo(String accessKey) {
		if (accessKey != null && !accessKey.isBlank() && tentativas != null
				&& !tentativas.permiteRequisicao(IpRateLimiter.S3_REQUEST, accessKey)) {
			throw s3Error(503, "SlowDown", "Muitas requisicoes para esta credencial. Tente de novo mais tarde.");
		}
	}

	/**
	 * Sem orçamento, nem o segredo é buscado: a tentativa barrada é recusada antes do trabalho.
	 *
	 * <p>O teto é por Access Key, não por IP: a Access Key é o alvo do teste, e o atacante pode
	 * trocar de IP. Limitar só por IP deixaria o ataque passar distribuído — e barraria um escritório
	 * inteiro por causa de um vizinho.</p>
	 */
	private void exigirOrcamento(String accessKey) {
		if (accessKey != null && !accessKey.isBlank() && tentativas != null
				&& !tentativas.permiteTentarAutenticacao(IpRateLimiter.S3_AUTH, accessKey)) {
			throw s3Error(429, "SlowDown",
				"Muitas assinaturas invalidas para esta credencial. Tente de novo mais tarde.");
		}
	}

	private void contaFalha(String accessKey) {
		if (accessKey != null && !accessKey.isBlank() && tentativas != null) {
			tentativas.registraFalhaDeAutenticacao(IpRateLimiter.S3_AUTH, accessKey);
		}
	}

	/**
	 * O serviço e a região do escopo SigV4 têm de ser os deste gateway (§4.56).
	 *
	 * <p><b>Antes:</b> o escopo era lido e usado na chave de assinatura, mas nunca conferido — uma
	 * requisição assinada para {@code ec2}, {@code execute-api} ou qualquer região era aceita com
	 * {@code 200}. O segredo é o mesmo, então a assinatura confere; o escopo é a única coisa que diz
	 * para o quê o cliente assinou, e o S3 recusa o que não é {@code s3}.</p>
	 *
	 * <p><b>Agora:</b> serviço tem de ser {@code s3}; região, a da instalação ({@link #REGION}) ou
	 * {@code us-east-1} (a região global do S3, que todo cliente usa por padrão). O resto é
	 * {@code 403 SignatureDoesNotMatch} — o código do S3 para escopo alheio.</p>
	 */
	private static void exigirEscopo(SigV4Verifier.Parsed parsed) {
		String motivo = SigV4Verifier.motivoDeEscopoInvalido(parsed, REGION);
		if (motivo != null) {
			throw s3Error(403, "SignatureDoesNotMatch", motivo);
		}
	}

	/**
	 * O bucket está no <b>escopo da credencial</b>.
	 *
	 * <p>Esta é a metade barata da pergunta. A outra metade — o bucket é do <b>dono</b>? — não cabe
	 * aqui porque a resposta depende do verbo: um {@code PUT} numa chave nova <b>cria</b> o bucket, então
	 * conferir antes da gravação recusaria o primeiro objeto de toda conta. Quem pergunta a donagem é
	 * {@link #requireBucketDoDono}, chamado onde o dado já existe ou vai nascer.</p>
	 */
	static void requireBucket(S3Credential credential, String bucket) {
		if (!credential.allowsBucket(bucket)) {
			throw s3Error(403, "AccessDenied", "A credencial nao permite este bucket.");
		}
	}

	/**
	 * O bucket pertence ao dono da credencial.
	 *
	 * <p>{@code allowedBucket} nulo significa "todos os buckets <b>do dono</b>", nunca "todos os buckets
	 * da rede". Sem esta conferência, uma credencial de escopo nulo — o padrão — lia, gravava e apagava
	 * em bucket de qualquer outra conta cuja chave conhecesse. O catálogo sempre soube o dono; o gateway
	 * é que não perguntava.</p>
	 *
	 * <p>O Storage não tem tabela de buckets: o nome nasce no primeiro upload, então "bucket do dono" é
	 * "o dono já gravou algo nele". <b>Ordem:</b> no {@code PUT} a conferência vem DEPOIS da gravação —
	 * é a gravação que cria o bucket do dono. Nos demais verbos, antes, com o dado já no catálogo.</p>
	 *
	 * <p><b>A lápide conta.</b> A régua é o bucket do dono ({@code bucketsOf}, só vivo) <b>ou</b> o
	 * bucket em que ele tem linha no catálogo, vivo ou lápide ({@code bucketHasObjectsOf}) — a mesma do
	 * {@code DeleteBucket} (§4.15). Só pelos vivos, o dono que apagava a última chave do bucket perdia o
	 * bucket para a própria leitura: o {@code GET} e o {@code HEAD} da lápide respondiam
	 * {@code 403 AccessDenied} ("não é do dono"), em vez do {@code 404 NoSuchKey} que a chave apagada
	 * merece (§4.23). Quem nunca gravou nada num bucket alheio continua barrado: a lápide é de quem a
	 * criou.</p>
	 */
	void requireBucketDoDono(S3Credential credential, String bucket) {
		if (!catalog.bucketsOf(credential.ownerUserId()).contains(bucket)
				&& !catalog.bucketHasObjectsOf(bucket, credential.ownerUserId())) {
			throw s3Error(403, "AccessDenied", "Este bucket nao e do dono da credencial.");
		}
	}

	/**
	 * O bucket ainda não pertence a ninguém — todo objeto vivo nele é desta credencial?
	 *
	 * <p>O Storage não tem tabela de buckets: o dono nasce do primeiro objeto. Um bucket cujos objetos
	 * vivos são todos desta credencial é, na prática, do dono — é o caso do primeiro upload. Basta um
	 * objeto de outra conta para o bucket ser alheio, e é isso que o {@code PUT} recusa.</p>
	 */
	boolean bucketSemDono(String bucket, String ownerUserId) {
		// `list` devolve no máximo `limit` linhas: 1000 cobre a pergunta prática (o bucket já tem
		// objeto de outra conta nas primeiras chaves). Um bucket maior que isso com objeto alheio só no
		// fim passaria — por isso a pergunta é feita na GRAVAÇÃO, cujo objeto entra na lista.
		return catalog.list(bucket, null, null, 1000).stream()
			.allMatch(o -> ownerUserId.equals(o.createdBy()));
	}

	/** Os cabeçalhos declarados em SignedHeaders, normalizados como o cliente assinou. */
	private static Map<String, String> signedHeaders(HttpServletRequest request, String signedHeaders) {
		Map<String, String> map = new LinkedHashMap<>();
		for (String name : signedHeaders.split(";")) {
			String value = header(request, name);
			map.put(name, SigV4Verifier.normalizeValue(value));
		}
		return map;
	}

	static String header(HttpServletRequest request, String name) {
		if ("host".equals(name)) {
			String host = request.getHeader("Host");
			return host == null ? request.getServerName() : host;
		}
		return request.getHeader(name);
	}

}