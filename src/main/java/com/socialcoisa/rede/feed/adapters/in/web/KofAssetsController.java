package com.socialcoisa.rede.feed.adapters.in.web;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.shared.web.SiteDomains;

/**
 * Os tres arquivos do KofScript, servidos na origem de conteudo (a mesma de `/pages`).
 *
 * Por que aqui: o quadro do Kof roda na origem de conteudo —sandbox sem `allow-same-origin`, entao
 * nem cookie, nem storage, nem DOM do app— e o `KofHtmlFrame` do app busca o interpretador por
 * fetch. Documento, interpretador e registro (`pacote.json`) precisam morar na origem separada,
 * juntos da pagina que eles rodam.
 *
 * O quadro e o proprio contrato de seguranca: a politica vem do `<meta>` do arquivo (unica fonte —
 * o cabecalho e extraido do mesmo texto, entao nao ha como divergirem) e so tem UMA parte que muda
 * por ambiente: `frame-ancestors`, resolvida no startup a partir dos dominios do site. O hash do
 * script inline ja sai do build do design-system (`scripts/montar-kof-dist.mjs`).
 *
 * Freios:
 *  - `script-src` do arquivo: blob: (o interpretador, apos o SHA-256 bater com o `pacote.json`) e
 *    o hash do modulo deste documento. Nada externo roda.
 *  - `connect-src 'none'`: o quadro nao faz rede; quem baixa e o pai, sem credencial, com CORS `*`
 *    nos dois arquivos publicos de dados.
 *  - o interpretador e servido `no-store`? Nao: e publico e versionado pelo deploy — `max-age` de
 *    um dia, e o `pacote.json` ao lado conta a versao. O documento do QUADRO sim e `no-store`: a
 *    lista de `frame-ancestors` pode mudar com o ambiente sem redeploy de arquivo.
 */
@RestController
class KofAssetsController {

	/** Placeholder deixado pelo build do design-system; resolvido no startup, por ambiente. */
	static final String ANCESTORS_PLACEHOLDER = "__KOF_FRAME_ANCESTORS__";

	/**
	 * O `<meta http-equiv="Content-Security-Policy">` do arquivo. Os atributos podem vir em linhas
	 * separadas (o formatador do build quebra tags longas), entao `[^>]*` faz o meio-campo —
	 * quebra de linha nao e `>`.
	 */
	private static final Pattern META_CSP = Pattern.compile(
		"(?is)<meta\\b[^>]*?http-equiv=\"Content-Security-Policy\"[^>]*?content=\"([^\"]*)\"[^>]*?>");

	private final byte[] quadro;
	private final String quadroCsp;
	private final byte[] runtime;
	private final byte[] pacote;

	/**
	 * `ancestorsExtras` existe para o ambiente local: o app roda em `http://localhost:5173`, que nao
	 * casa com o `https://<dominio>` derivado do site. Preenchido, ele substitui a lista derivada;
	 * vazio (todo ambiente real), vale o site. E configuracao de servidor, nunca do conteudo.
	 */
	KofAssetsController(SiteDomains siteDomains,
			@org.springframework.beans.factory.annotation.Value("${rede.kof.frame-ancestors:}") String ancestorsExtras)
			throws IOException {
		String resolved = resolverAncestors(lerRecurso("kof/kof-sandbox.html"), siteDomains, ancestorsExtras);
		String csp = cspDoDocumento(resolved);
		if (resolved.contains(ANCESTORS_PLACEHOLDER)) {
			throw new IllegalStateException("kof-sandbox.html com placeholder nao resolvido");
		}
		this.quadro = resolved.getBytes(StandardCharsets.UTF_8);
		this.quadroCsp = csp;
		this.runtime = lerRecurso("kof/kof-runtime.mjs").getBytes(StandardCharsets.UTF_8);
		this.pacote = lerRecurso("kof/pacote.json").getBytes(StandardCharsets.UTF_8);
	}

	@GetMapping(value = "/kof/kof-sandbox.html", produces = MediaType.TEXT_HTML_VALUE)
	ResponseEntity<byte[]> quadro() {
		return ResponseEntity.ok()
			.contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
			.header("Content-Security-Policy", quadroCsp)
			.header("X-Content-Type-Options", "nosniff")
			.header("Referrer-Policy", "no-referrer")
			.cacheControl(CacheControl.noStore())
			.body(quadro);
	}

	/** O interpretador oficial — publico; o pai o busca sem credencial e confere contra o pacote. */
	@GetMapping(value = "/kof/kof-runtime.mjs", produces = "text/javascript;charset=UTF-8")
	ResponseEntity<byte[]> runtime() {
		return base()
			.header("Access-Control-Allow-Origin", "*")
			.cacheControl(CacheControl.maxAge(java.time.Duration.ofDays(1)).cachePublic())
			.body(runtime);
	}

	@GetMapping(value = "/kof/pacote.json", produces = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<byte[]> pacote() {
		return base()
			.header("Access-Control-Allow-Origin", "*")
			// O hash mora aqui: se ele envelhecer mais que o runtime, a dupla fica inconsistente —
			// o pacote revalida, o arquivo grande fica.
			.cacheControl(CacheControl.noCache())
			.body(pacote);
	}

	private static ResponseEntity.BodyBuilder base() {
		return ResponseEntity.ok()
			.header("X-Content-Type-Options", "nosniff")
			.header("Referrer-Policy", "no-referrer");
	}

	/** A politica declarada no `<meta>` do documento — a mesma que vai no cabecalho. */
	static String cspDoDocumento(String html) {
		Matcher meta = META_CSP.matcher(html);
		if (!meta.find()) {
			throw new IllegalStateException("kof-sandbox.html sem <meta> de Content-Security-Policy");
		}
		return meta.group(1);
	}

	/** `frame-ancestors` = os dominios do site (principal e espelhos), como na politica das paginas. */
	static String resolverAncestors(String html, SiteDomains siteDomains) {
		return resolverAncestors(html, siteDomains, "");
	}

	static String resolverAncestors(String html, SiteDomains siteDomains, String ancestorsExtras) {
		String ancestors = ancestorsExtras != null && !ancestorsExtras.isBlank() ? ancestorsExtras.trim()
			: siteDomains.all().stream()
				.map(d -> "https://" + d + " https://*." + d)
				.collect(Collectors.joining(" "));
		return html.replace(ANCESTORS_PLACEHOLDER, ancestors);
	}

	private static String lerRecurso(String caminho) throws IOException {
		try (InputStream in = new ClassPathResource(caminho).getInputStream()) {
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
	}
}
