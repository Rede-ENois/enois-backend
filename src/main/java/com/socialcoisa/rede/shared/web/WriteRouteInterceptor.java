package com.socialcoisa.rede.shared.web;

import java.util.List;

import java.io.IOException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.servlet.HandlerInterceptor;

import com.socialcoisa.rede.moderation.application.HoneypotGuard;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Fail-closed para escrita: todo POST/PUT/PATCH/DELETE exige sessão, exceto os fluxos públicos
 * explicitamente listados (entrar, cadastrar, recuperar senha, confirmar e-mail, OAuth e o token
 * interno dos jogos). Rota nova de escrita nasce protegida mesmo que o controller esqueça.
 *
 * O controller continua validando dono/papel; esta é a rede de segurança. `/admin/**` fica com o
 * {@link AdminRouteInterceptor}, que é mais restritivo (exige admin, não só sessão).
 */
@Component
class WriteRouteInterceptor implements HandlerInterceptor {

	/** Fluxos que existem justamente para quem ainda não tem sessão. */
	/**
	 * Pacote visivel de proposito: o teste que varre TODAS as rotas de escrita
	 * (AutomatedWritePathsTests) compara esta lista com o catalogo esperado — se alguem abrir
	 * mais um fluxo publico sem querer, o teste quebra.
	 */
	static final List<String> PUBLIC_WRITES = List.of(
		"/auth/signup",
		"/auth/login",
		"/auth/refresh",
		// Logout only revokes the credentials the caller sends; it must work once the access token
		// has expired, or the refresh cookie would outlive the "logout".
		"/auth/logout",
		"/auth/email/verify",
		"/auth/email/resend",
		"/auth/password/forgot",
		"/auth/password/reset",
		"/auth/2fa/verify",
		"/auth/2fa/resend",
		"/auth/2fa/email/request",
		"/auth/2fa/email/confirm",
		// Formulário público de contribuição da landing: limitado por IP e pelo gate de origem.
		"/contributors/applications",
		"/auth/oauth/*/callback",
		"/auth/oauth/*/token",
		"/games/tokens/validate",
		// GitHub não tem sessão no app: a autenticação é o HMAC X-Hub-Signature-256 do webhook.
		"/webhooks/github",
		"/webhooks/edraw/payments",
		// Pix da compra de faíscas: HMAC X-Coin-Signature/X-Signature sobre o corpo cru.
		"/webhooks/coin/purchases/payments",
		// Didit idem: sem sessão, autenticação por HMAC X-Signature sobre o corpo cru. O webhook
		// não aprova ninguém — só sinaliza para o backend reler o desfecho no provedor.
		"/webhooks/didit",
		// RFC 8058 one-click unsubscribe: the mail client POSTs without a session. The encrypted
		// token in the URL is the authorization and the only effect is turning e-mails off.
		// Tradução de post sob demanda: o post é público para leitura e a rota só devolve texto
		// traduzido; o limite é por IP e o motor (LibreTranslate) é interno.
		"/feed/posts/*/translations",
		"/blogs/descadastrar",
		"/notifications/digest/unsubscribe",
		// Servidor de reunião perguntando se alguém pode entrar numa chamada ou numa sessão de
		// mentoria: servidor não tem sessão de navegador. A credencial é o segredo compartilhado,
		// conferido no controller.
		"/calls/*/gateway/entry/*",
		"/mentoring/*/gateway/entry/*",
		// CI de produção publicando as "Novidades" do deploy: servidor não tem sessão; a
		// credencial é o token de serviço X-Deploy-Token, conferido no controller (fail-closed).
		"/internal/novidades-deploy",
		// Rede cooperativa: um nó não tem sessão de navegador. O enroll é autenticado pelo token de
		// provisionamento de uso único e o heartbeat pela API key do nó (X-Node-Id + X-Node-Key),
		// conferidos no controller — fail-closed como as rotas internas.
		"/network/nodes/enroll",
		"/network/nodes/heartbeat",
		// Nó BROWSER (V409): o runtime pode estar sem sessão restaurada. Desafio é público e só
		// prova posse (uso único, expira em minutos); a renovação de credencial exige assinatura da
		// chave do dispositivo e o heartbeat exige a credencial bearer curta — os dois conferidos
		// no BrowserNodeService, fail-closed. Registro, limites e revogação continuam com sessão.
		"/network/browser-nodes/challenge",
		"/network/browser-nodes/me/credential",
		"/network/browser-nodes/me/heartbeat",
		// Etapa D: consumo de uso único de permissão temporária. O dispositivo prova a posse pela
		// credencial bearer curta + geração da permissão; conceder/revogar continuam com sessão.
		"/network/browser-nodes/me/permissions/consume",
		// Etapa F: sinalização WebRTC (envio e confirmação do recebido) usa a credencial bearer curta
		// do dispositivo, conferida no BrowserSignalingService; só passa oferta/resposta/ICE.
		"/network/browser-nodes/me/signals",
		"/network/browser-nodes/me/signals/*",
		// Renovação do certificado mTLS do nó (brief §10): mesmo credencial de nó, e o nó não tem
		// sessão de navegador. O controller confere X-Node-Id + X-Node-Key antes de assinar.
		"/network/nodes/me/certificate",
		// O nó declara o que consegue executar (V390, brief §8.2 "Health checks"). Mesma credencial
		// de nó, conferida no controller; a config assinada continua sendo a única fonte de
		// permissão, e o controller recorta a declaração pelos tipos que ela autoriza.
		"/network/nodes/me/executor-capabilities",
		// Cópia do banco no nó de reserva (V364): o nó confirma a própria cópia. Mesma credencial
		// de nó (X-Node-Id + X-Node-Key), conferida no controller; o GET do dump é leitura e não
		// passa por aqui.
		"/network/standby/complete",
		// #953: o nó conta que não conseguiu gravar/restaurar a cópia — mesma credencial de nó.
		"/network/standby/failed",
		// Fase 2: o nó devolve o resultado da tarefa. Mesma credencial de nó (X-Node-Id + X-Node-Key),
		// conferida no controller. O GET /network/tasks/next não entra aqui: só escrita exige sessão.
		"/network/tasks/*/result",
		// Fase 3: o nó de borda confirma o que sincronizou e pede a reconciliação. Mesma credencial
		// de nó; as leituras de conteúdo são GET e não passam por aqui.
		"/network/content/*/*/synced",
		"/network/content/reconcile",
		// Fase 3: o nó de mídia devolve o arquivo transcodificado. Mesma credencial de nó; além
		// dela o controller exige o perfil NODE_MEDIA e a tarefa designada a este nó.
		"/network/media/*/result",
		// Fase 3: o nó de mídia devolve o JPEG da miniatura. Mesma credencial de nó e mesmas
		// checagens de perfil/designação do transcode.
		"/network/media/*/thumbnail/result",
		// Storage (fase 1): o nó grava o corpo de um objeto do catálogo. Mesma credencial de nó
		// (X-Node-Id + X-Node-Key), e o controller exige o perfil NODE_STORAGE — disco não dá
		// permissão. Os GET de leitura não passam por aqui.
		"/network/storage/objects/*",
		// Fase 3: a réplica confirma a cópia que o Control Plane designou. Mesma credencial de nó,
		// mesmo motivo da rota acima — e a confirmação só vale para quem foi designado.
		"/network/storage/objects/*/replica",
		// Inventário: o nó poda do próprio disco os corpos que o catálogo não atribui mais a ele.
		// Mesma credencial de nó (X-Node-Id + X-Node-Key), e o serviço só aceita o nó cujo id é o
		// dono do disco — um nó qualquer não apaga o disco de outro.
		"/network/storage/inventory/purge",
		// Varredura do proprio no: ele devolve o que mediu no disco dele, e o Control Plane so
		// rebaixa as copias que SAO deste no (o filtro por dono e no servico). Mesma credencial.
		"/network/storage/scrub",
		// Inscrição para servir um nó (V324): o formulário é público por definição — quem quer
		// oferecer uma máquina pode não ter conta —, limitado por IP no controller. O link de
		// exibição é autenticado pelo PRÓPRIO token de uso único, que só existe no e-mail de
		// aprovação. Nenhum dos dois cria nó: criam inscrição e mostram a chave uma vez.
		"/network/join/applications",
		"/network/join/reveal");

	private static final Logger LOG = LoggerFactory.getLogger(WriteRouteInterceptor.class);

	private final AntPathMatcher matcher = new AntPathMatcher();
	private final CurrentUserResolver currentUserResolver;
	private final HoneypotGuard honeypots;

	WriteRouteInterceptor(CurrentUserResolver currentUserResolver, HoneypotGuard honeypots) {
		this.currentUserResolver = currentUserResolver;
		this.honeypots = honeypots;
	}

	@Override
	public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
			throws IOException {
		if (!isWrite(request.getMethod())) {
			return true;
		}
		String path = path(request);
		if (path.startsWith("/admin/") || path.equals("/admin")) {
			return true;
		}
		if (PUBLIC_WRITES.stream().anyMatch(pattern -> matcher.match(pattern, path))) {
			return true;
		}
		// Gateway S3 (brief §11): o SDK não tem sessão de navegador — a credencial é o par
		// Access Key/Secret Key ASSINADO (AWS SigV4), conferido no próprio gateway. Não entra em
		// PUBLIC_WRITES de propósito: aquela lista é "entrada pública" e esta rota não é pública, é
		// autenticada por outro esquema. Sem assinatura válida a resposta é 403 com o XML de erro do
		// S3, e o teste AutomatedWritePathsTests exige exatamente isso — 403 sem o documento do
		// gateway não passa.
		if (isS3Gateway(path)) {
			return true;
		}

		// O recurso da sanção tem resolução própria: a pessoa suspensa continua lendo as decisões
		// dela e o token é conferido sem exigir o que a suspensão bloqueia.
		CurrentUser user = "POST".equals(request.getMethod()) && "/me/sanctions/appeals".equals(path)
			? currentUserResolver.resolveSanctions(request.getHeader("X-Session-Token"))
			: currentUserResolver.resolve(request.getHeader("X-Session-Token"));

		// Campo-armadilha preenchido (marcado pelo DecoyBodyFilter antes do controller). O cadastro
		// declara o campo e devolve a própria resposta falsa; post e comentário declaram o campo e
		// respondem falso no formato do app; em empresas o `website` é o site da empresa, um campo
		// real e validado, e não se descarta. Qualquer outra escrita é descartada aqui, sem chegar
		// ao controller, com sucesso falso.
		if (request.getAttribute(HoneypotGuard.DECOY_ATTRIBUTE) instanceof String trap && !declaresRealWebsite(path)) {
			honeypots.triggered(user.id().value(), trap, path);
			if (!keepsOwnTrap(path)) {
				faked(request, response);
				return false;
			}
		}
		return true;
	}

	/**
	 * Rotas onde `website` é um campo real do formulário de empresas (o site da empresa): o
	 * conteúdo ali é validado pelo serviço e não é armadilha. Comparação por segmento inteiro:
	 * `/empresasXYZ` não é uma rota de empresa.
	 */
	private static boolean declaresRealWebsite(String path) {
		return path.equals("/empresas") || path.startsWith("/empresas/")
			|| path.startsWith("/admin/empresas/");
	}

	/**
	 * Rotas cujo controller lê o próprio `website` e devolve a resposta falsa: o cadastro, o post
	 * e o comentário de post. As outras escritas que terminam em `/comments` (editar, fixar,
	 * reagir) NÃO leem o campo e precisam do descarte aqui — senão bane e grava.
	 */
	private static boolean keepsOwnTrap(String path) {
		return path.equals("/auth/signup") || path.equals("/feed/posts")
			|| path.matches("/feed/posts/[^/]+/comments");
	}

	/** As escritas que criam recurso com id (quem responde 201 `{"id":...}` no sucesso). */
	private static boolean criaRecurso(String path) {
		return path.equals("/feed/posts") || path.equals("/auth/signup")
			|| path.matches("/feed/posts/[^/]+/comments");
	}

	/**
	 * A resposta que o controller teria dado: escrita de criação devolve o recurso com um id que
	 * não existe; o resto devolve sucesso vazio. Nada do corpo da tentativa é ecoado.
	 */
	private void faked(HttpServletRequest request, HttpServletResponse response) throws IOException {
		boolean creates = "POST".equalsIgnoreCase(request.getMethod()) && criaRecurso(path(request));
		response.setStatus(creates ? 201 : 200);
		response.setContentType("application/json");
		response.setCharacterEncoding("UTF-8");
		response.getWriter().write(creates
			? "{\"id\":\"honeypot_" + java.util.UUID.randomUUID().toString().replace("-", "") + "\"}"
			: "{}");
		response.getWriter().flush();
	}

	/** O prefixo do gateway S3. Um só lugar decide, para a rota e a checagem não divergirem. */
	static boolean isS3Gateway(String path) {
		return path.equals("/s3") || path.startsWith("/s3/");
	}

	private boolean isWrite(String method) {
		return "POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method)
			|| "PATCH".equalsIgnoreCase(method) || "DELETE".equalsIgnoreCase(method);
	}

	private String path(HttpServletRequest request) {
		String path = request.getRequestURI();
		String context = request.getContextPath();
		if (context != null && !context.isEmpty() && path.startsWith(context)) {
			path = path.substring(context.length());
		}
		return path;
	}
}
