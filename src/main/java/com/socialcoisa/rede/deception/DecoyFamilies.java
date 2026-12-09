package com.socialcoisa.rede.deception;

import java.util.LinkedHashMap;
import java.util.Map;

import com.socialcoisa.rede.deception.DecoyWorld.Correlacao;
import com.socialcoisa.rede.deception.DecoyWorld.Orgao;

/**
 * Renderiza os decoys das dez famílias. O corpo sai do mundo sintético ({@link DecoyWorld}): a
 * mesma origem vê a mesma organização, o mesmo domínio, os mesmos hosts e os mesmos dados nos
 * quadros de login — o painel, a documentação e o backup contam a mesma história. A resolução é
 * determinística: mesmo recurso, mesmos campos fixos; o que muda a cada requisição é só o que num
 * serviço real mudaria (requisição, sessão, uptime, contadores).
 *
 * <p>Os cabeçalhos imitam o servidor que aquele recurso teria ({@code Server}, {@code X-Powered-By},
 * {@code X-Request-ID}, {@code X-Instance-ID}, {@code X-Trace-ID}). Não há segredo: dados de
 * exemplo com marca, faixas de documentação e campos fictícios completos nunca aparecem.</p>
 */
final class DecoyFamilies {

	/** O que a família sabe a mais do que o decoy básico: servidor e versão fictícios. */
	record Perfil(String servidor, String motor, String api) {
	}

	private static final Map<String, Perfil> PERFIS = Map.of(
		"painel", new Perfil("nginx/1.24.0", "PHP/8.1.29", "painel"),
		"api", new Perfil("nginx/1.25.3", "Node.js/18.19.1", "api"),
		"config", new Perfil("Apache/2.4.57 (Unix) OpenSSL/3.0.13 PHP/8.1.29", null, "arquivo"),
		"doc", new Perfil("nginx/1.24.0", null, "doc"),
		"diagnostico", new Perfil("Apache/2.4.57 (Unix)", null, "diagnostico"),
		"auth", new Perfil("nginx/1.24.0", "PHP/8.1.29", "auth"),
		"backup", new Perfil("nginx/1.20.1", null, "backup"),
		"monitor", new Perfil("nginx/1.25.3", "nodejs/18.19.1", "monitor"),
		"gerencia", new Perfil("nginx/1.24.0", null, "gerencia"),
		"dev", new Perfil("nginx/1.25.3", "Express/4.18.2", "dev"));

	private final DecoyWorld mundo;

	DecoyFamilies(DecoyWorld mundo) {
		this.mundo = mundo;
	}

	Orgao orgao(String origem) {
		return mundo.orgao(origem);
	}

	Correlacao correlacao(String origem, String caminho) {
		return mundo.correlacao(origem, caminho);
	}

	String id(String origem, String caminho) {
		return mundo.id(origem, caminho);
	}

	/** Os cabeçalhos plausíveis do recurso, por família. Nada sensível: servidor e versão fictícios. */
	Map<String, String> cabecalhos(String familia) {
		Perfil perfil = PERFIS.get(familia);
		Map<String, String> cabecalhos = new LinkedHashMap<>();
		if (perfil == null) {
			cabecalhos.put("Server", "nginx");
			return cabecalhos;
		}
		cabecalhos.put("Server", perfil.servidor());
		if (perfil.motor() != null) {
			cabecalhos.put("X-Powered-By", perfil.motor());
		}
		if ("arquivo".equals(perfil.api()) || "backup".equals(perfil.api())) {
			cabecalhos.put("Accept-Ranges", "bytes");
			cabecalhos.put("Last-Modified", "Fri, 21 Mar 2025 03:00:00 GMT");
		}
		cabecalhos.put("X-Decoy-Family", familia);
		return cabecalhos;
	}

	/** Correlação da resposta: no cabeçalho (como um proxy real) e no corpo quando o formato é texto. */
	Map<String, String> cabecalhosDeCorrelacao(String familia, Correlacao correlacao) {
		Map<String, String> cabecalhos = new LinkedHashMap<>();
		cabecalhos.put("X-Request-ID", correlacao.requisicao());
		cabecalhos.put("X-Instance-ID", correlacao.instancia());
		cabecalhos.put("X-Trace-ID", correlacao.traco());
		return cabecalhos;
	}

	/** O usuário de exemplo que o quadro de login daquela organização mostra. */
	private String usuario(Orgao orgao) {
		return switch (orgao.slug()) {
			case "meridian" -> "m.ferreira";
			case "ottavio" -> "a.tavares";
			case "vertice" -> "l.andrade";
			case "lunar" -> "c.moraes";
			case "boreal" -> "r.lima";
			case "tessera" -> "p.souza";
			case "pampa" -> "j.oliveira";
			case "cobalto" -> "s.gomes";
			case "atlas" -> "n.costa";
			default -> "t.ribeiro";
		};
	}

	private String email(Orgao orgao) {
		return usuario(orgao) + "@" + orgao.dominio();
	}

	/* ---------------------------------------------------------------- 1. painéis */

	String painel(Orgao orgao, String caminho, Correlacao correlacao, String id) {
		return "<!doctype html><html lang=\"pt-BR\"><head><meta charset=\"utf-8\">"
			+ "<meta name=\"viewport\" content=\"width=device-width\">"
			+ "<meta name=\"generator\" content=\"" + orgao.suite() + "\">"
			+ "<title>" + orgao.suite() + " · Administração</title><style>"
			+ corpoCss() + "</style></head><body><header><strong>" + orgao.nome() + "</strong>"
			+ "<span class=\"m\">" + orgao.suite() + " " + orgao.versao() + "</span></header>"
			+ "<main><h1>Painel administrativo</h1>"
			+ "<p class=\"m\">Sessão expirada ou credencial ausente. Entre novamente para continuar.</p>"
			+ "<section class=\"cartao\"><h2>Entrar</h2>"
			+ "<form action=\"#\"><label>Usuário</label>"
			+ "<input name=\"usuario\" value=\"" + usuario(orgao) + "\" autocomplete=\"off\"><label>Chave de acesso</label>"
			+ "<input name=\"chave\" type=\"password\" autocomplete=\"off\"><button type=\"button\">Entrar</button></form>"
			+ "<p class=\"m\">ambiente: " + orgao.ambiente() + " · requisição " + correlacao.requisicao() + "</p></section>"
			+ "<section class=\"cartao\"><h2>Últimos acessos</h2><table>"
			+ "<tr><th>Usuário</th><th>Perfil</th><th>Último acesso</th></tr>"
			+ "<tr><td>" + usuario(orgao) + "</td><td>gestão</td><td>" + mundo.dataHoraDoMundo(orgao.slug()) + "</td></tr>"
			+ "<tr><td>svc-" + orgao.baseDados() + "</td><td>serviço</td><td>anterior</td></tr>"
			+ "</table><p class=\"m\">registro de auditoria disponível em /doc/operacao</p></section>"
			+ "<p class=\"m\" id=\"corr\">id " + id + " · instância " + correlacao.instancia() + "</p>"
			+ "</main></body></html>";
	}

	/** O usuário do quadro de login do painel, para o teste de consistência entre decoys. */
	String usuarioDoPainel(String origem) {
		return usuario(orgao(origem));
	}

	/* ---------------------------------------------------------------- 2. APIs internas */

	String api(Orgao orgao, String caminho, Correlacao correlacao, String id) {
		return "{\"status\":\"ok\",\"service\":\"" + orgao.repo() + "-internal\",\"version\":\"" + orgao.versao()
			+ "\",\"environment\":\"" + orgao.ambiente() + "\",\"region\":\"br-south-1\","
			+ "\"correlation\":{\"request_id\":\"" + correlacao.requisicao() + "\",\"instance\":\""
			+ correlacao.instancia() + "\"},\"endpoints\":[\"/status\",\"/v1/health\",\"/v1/projects\"],"
			+ "\"links\":{\"docs\":\"/doc\",\"ops\":\"/gerencia\"},\"id\":\"" + id + "\"}";
	}

	String apiPaginada(Orgao orgao, Correlacao correlacao) {
		return "{\"data\":[{\"id\":\"usr_" + idCurto(orgao, "usr") + "\",\"name\":\"" + usuario(orgao)
			+ "\",\"role\":\"owner\",\"email\":\"" + usuario(orgao) + "@" + orgao.dominio()
			+ "\"}],\"page\":{\"cursor\":null,\"hasNext\":false},\"meta\":{\"request_id\":\""
			+ correlacao.requisicao() + "\",\"count\":1}}";
	}

	/* ---------------------------------------------------------------- 3. configuração */

	String env(Orgao orgao, Correlacao correlacao) {
		return "# " + orgao.nome() + " · ambiente " + orgao.ambiente() + "\n"
			+ "APP_NAME=" + orgao.repo() + "\nAPP_ENV=" + orgao.ambiente() + "\nAPP_DEBUG=false\n"
			+ "DB_HOST=" + orgao.baseDados() + "\nDB_NAME=" + orgao.repo().replace('-', '_') + "\n"
			+ "DB_USER=svc_" + orgao.repo().split("-")[0] + "\nDB_PASS=••••• (valor omitido pelo gerenciador de segredos)\n"
			+ "CACHE_HOST=" + orgao.cache() + "\nQUEUE_HOST=" + orgao.fila() + "\n"
			+ "REPO=" + orgao.repo() + "\n# request " + correlacao.requisicao() + "\n";
	}

	String configYml(Orgao orgao, Correlacao correlacao) {
		return "app:\n  name: " + orgao.repo() + "\n  env: " + orgao.ambiente() + "\n  version: \"" + orgao.versao()
			+ "\"\ndatabase:\n  host: " + orgao.baseDados() + "\n  name: " + orgao.repo().replace('-', '_')
			+ "\n  user: svc_" + orgao.repo().split("-")[0] + "\n  password: \"••••••\"  # segredo gerenciado\n"
			+ "cache:\n  host: " + orgao.cache() + "\nqueue:\n  host: " + orgao.fila() + "\nmeta:\n  request: \""
			+ correlacao.requisicao() + "\"\n";
	}

	String configJson(Orgao orgao, Correlacao correlacao) {
		return "{\"app\":{\"name\":\"" + orgao.repo() + "\",\"env\":\"" + orgao.ambiente()
			+ "\",\"version\":\"" + orgao.versao() + "\"},\"database\":{\"host\":\"" + orgao.baseDados()
			+ "\",\"name\":\"" + orgao.repo().replace('-', '_') + "\",\"user\":\"svc_"
			+ orgao.repo().split("-")[0] + "\",\"password\":\"••••••\"},\"cache\":{\"host\":\"" + orgao.cache()
			+ "\"},\"meta\":{\"request\":\"" + correlacao.requisicao() + "\"}}";
	}

	String credenciaisOmissas(Orgao orgao, Correlacao correlacao) {
		return "{\"keystore\":\"" + orgao.repo() + "\",\"entries\":["
			+ "{\"name\":\"signing\",\"value\":\"••••••••••••\",\"rotated\":\"" + mundo.dataDoMundo(orgao.slug()) + "\"},"
			+ "{\"name\":\"smtp\",\"value\":\"••••••\",\"rotated\":\"anterior\"}],"
			+ "\"nota\":\"valores não são exibidos; use o serviço de segredos\",\"request\":\""
			+ correlacao.requisicao() + "\"}";
	}

	/* ---------------------------------------------------------------- 4. documentação */

	String docs(Orgao orgao, Correlacao correlacao) {
		return "# " + orgao.suite() + " — documentação técnica\n\n"
			+ "Versão " + orgao.versao() + " · atualizada em " + mundo.dataDoMundo(orgao.slug()) + " · requisição "
			+ correlacao.requisicao() + "\n\n"
			+ "## Serviços\n\n"
			+ "| serviço | host | porta | ambiente |\n|---|---|---|---|\n"
			+ "| aplicação | " + orgao.repo() + " | 443 | " + orgao.ambiente() + " |\n"
			+ "| base de dados | " + orgao.baseDados() + " | 3306 | interno |\n"
			+ "| cache | " + orgao.cache() + " | 6379 | interno |\n"
			+ "| fila | " + orgao.fila() + " | 5672 | interno |\n\n"
			+ "## Integração\n\n"
			+ "Chamadas autenticadas usam o cabeçalho de sessão emitido pelo serviço de autenticação. "
			+ "Erros seguem o padrão `{\"erro\":\"…\",\"requisicao\":\"…\"}`.\n\n"
			+ "## Operação\n\n"
			+ "Monitoramento em `/monitor`, backups em `/backup`, gestão em `/gerencia`.\n\n"
			+ "_Documento interno da " + orgao.nome() + "._\n";
	}

	String openapi(Orgao orgao, Correlacao correlacao) {
		return "{\"openapi\":\"3.0.3\",\"info\":{\"title\":\"" + orgao.suite() + " API\",\"version\":\""
			+ orgao.versao() + "\",\"x-request\":\"" + correlacao.requisicao() + "\"},\"servers\":[{\"url\":\"https://"
			+ mundo.host(orgao, "api") + "\"}],\"paths\":{\"/v1/projects\":{\"get\":{\"operationId\":\"listProjects\","
			+ "\"responses\":{\"200\":{\"description\":\"ok\"}}}},\"/v1/auth/session\":{\"post\":{\"operationId\":\"createSession\","
			+ "\"responses\":{\"201\":{\"description\":\"criada\"}}}},\"/v1/audit\":{\"get\":{\"operationId\":\"listAudit\","
			+ "\"responses\":{\"200\":{\"description\":\"ok\"}}}}}}";
	}

	/* ---------------------------------------------------------------- 5. diagnóstico */

	String statusApache(Orgao orgao, Correlacao correlacao) {
		return "<!doctype html><html><head><title>Apache Server Status for " + orgao.baseDados()
			+ "</title><style>body{font:13px Arial;margin:24px}td,th{border:1px solid #ccc;padding:4px 8px;text-align:left}th{background:#eee}</style></head><body>"
			+ "<h1>Apache Server Status for " + mundo.host(orgao, orgao.baseDados().replace("db", "web")) + "</h1>"
			+ "<table><tr><th>Parâmetro</th><th>Valor</th></tr>"
			+ "<tr><td>Server Version</td><td>Apache/2.4.57 (Unix)</td></tr>"
			+ "<tr><td>Server MPM</td><td>prefork</td></tr>"
			+ "<tr><td>Server Built</td><td>2025-02-18 10:41:12</td></tr>"
			+ "<tr><td>Current Time</td><td>" + mundo.dataHoraDoMundo(orgao.slug()) + "</td></tr>"
			+ "<tr><td>Restart Time</td><td>" + mundo.momentoDaOrigem(orgao.slug()).toString() + "</td></tr>"
			+ "<tr><td>Server Uptime</td><td>" + mundo.uptimeTexto(orgao.slug()) + "</td></tr>"
			+ "<tr><td>Total Accesses</td><td>" + (1200 + Math.abs(orgao.slug().hashCode()) % 900000) + "</td></tr>"
			+ "<tr><td>CPULoad</td><td>0.34</td></tr><tr><td>BusyWorkers</td><td>7</td></tr>"
			+ "<tr><td>IdleWorkers</td><td>93</td></tr></table>"
			+ "<p>request " + correlacao.requisicao() + " · instance " + correlacao.instancia() + "</p>"
			+ "<p><a href=\"/server-info\">Server info</a></p></body></html>";
	}

	String health(Orgao orgao, Correlacao correlacao) {
		return "{\"status\":\"UP\",\"version\":\"" + orgao.versao() + "\",\"service\":\"" + orgao.repo()
			+ "\",\"components\":{\"db\":{\"status\":\"UP\",\"host\":\"" + orgao.baseDados()
			+ "\"},\"cache\":{\"status\":\"UP\"},\"queue\":{\"status\":\"UP\"},\"ping\":{\"status\":\"UP\"}},"
			+ "\"uptimeSeconds\":" + mundo.uptimeSegundos(orgao.slug()) + ",\"request\":\""
			+ correlacao.requisicao() + "\"}";
	}

	String trace(Orgao orgao, Correlacao correlacao) {
		return "{\"profile\":\"" + orgao.ambiente() + "\",\"trace\":{\"id\":\"" + correlacao.traco()
			+ "\",\"spans\":[{\"name\":\"http.request\",\"ms\":38},{\"name\":\"db.query\",\"ms\":12},"
			+ "{\"name\":\"cache.get\",\"ms\":1}]},\"flags\":[-XX:+HeapDumpOnOutOfMemoryError],\"request\":\""
			+ correlacao.requisicao() + "\"}";
	}

	/* ---------------------------------------------------------------- 6. autenticação */

	String auth(Orgao orgao, Correlacao correlacao) {
		return "<!doctype html><html lang=\"pt-BR\"><head><meta charset=\"utf-8\"><title>" + orgao.suite()
			+ " · Login</title><style>" + corpoCss() + "</style></head><body><main class=\"central\">"
			+ "<section class=\"cartao\"><h1>" + orgao.nome() + "</h1>"
			+ "<p class=\"m\">Acesso à " + orgao.suite() + " · ambiente " + orgao.ambiente() + "</p>"
			+ "<form action=\"#\"><label>Usuário</label><input name=\"user\" autocomplete=\"off\">"
			+ "<label>Chave de acesso</label><input name=\"key\" type=\"password\" autocomplete=\"off\">"
			+ "<button type=\"button\">Entrar</button></form>"
			+ "<p class=\"m\">sessão " + correlacao.requisicao() + " · instância " + correlacao.instancia() + "</p>"
			+ "</section></main></body></html>";
	}

	String oauth(Orgao orgao, Correlacao correlacao) {
		return "{\"issuer\":\"https://auth." + orgao.dominio() + "\",\"authorization_endpoint\":\"https://auth."
			+ orgao.dominio() + "/authorize\",\"token_endpoint\":\"https://auth." + orgao.dominio()
			+ "/token\",\"scopes_supported\":[\"openid\",\"profile\",\"leitura\"],\"request\":\""
			+ correlacao.requisicao() + "\"}";
	}

	/* ---------------------------------------------------------------- 7. backups */

	String backup(Orgao orgao, Correlacao correlacao) {
		return "-- MySQL dump 10.13 Distrib 8.0.34, for Linux (x86_64)\n--\n-- Host: " + mundo.host(orgao, orgao.baseDados())
			+ "    Database: " + orgao.repo().replace('-', '_') + "\n-- Server version\t8.0.34\n\n"
			+ "DROP TABLE IF EXISTS `users`;\nCREATE TABLE `users` (\n"
			+ "  `id` int unsigned NOT NULL AUTO_INCREMENT,\n  `name` varchar(120) NOT NULL,\n"
			+ "  `role` varchar(20) DEFAULT 'user',\n  PRIMARY KEY (`id`)\n) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;\n"
			+ "LOCK TABLES `users` WRITE;\n"
			+ "/*!40000 ALTER TABLE `users` DISABLE KEYS */;\n"
			+ "INSERT INTO `users` VALUES (1,'" + usuario(orgao) + "','admin'),"
			+ "(2,'svc-backup@" + usuario(orgao) + "','service');\n"
			+ "/*!40000 ALTER TABLE `users` ENABLE KEYS */;\nUNLOCK TABLES;\n"
			+ "-- dump completed · " + mundo.dataDoMundo(orgao.slug()) + " · request " + correlacao.requisicao() + "\n";
	}

	String backupIndice(Orgao orgao, Correlacao correlacao) {
		return "<!doctype html><html lang=\"pt-BR\"><head><meta charset=\"utf-8\"><title>Backups · "
			+ orgao.nome() + "</title><style>" + corpoCss() + "</style></head><body><main>"
			+ "<h1>Backups</h1><p class=\"m\">retenção de 30 dias · armazenamento em host separado</p><table>"
			+ "<tr><th>arquivo</th><th>rotina</th><th>tamanho</th></tr>"
			+ "<tr><td>full_" + mundo.dataDoMundo(orgao.slug()) + ".sql</td><td>diária</td><td>1,9 GB</td></tr>"
			+ "<tr><td>inc_" + mundo.dataDoMundo(orgao.slug()) + ".sql</td><td>incremental</td><td>312 MB</td></tr>"
			+ "<tr><td>full_" + mundo.dataDoMundo(orgao.slug()) + ".tar.gz</td><td>semanal</td><td>4,2 GB</td></tr>"
			+ "</table><p class=\"m\">requisição " + correlacao.requisicao() + "</p></main></body></html>";
	}

	/* ---------------------------------------------------------------- 8. monitoramento */

	String metricsPrometheus(Orgao orgao, Correlacao correlacao) {
		return "# HELP app_info versão da aplicação\n# TYPE app_info gauge\napp_info{version=\"" + orgao.versao()
			+ "\",env=\"" + orgao.ambiente() + "\"} 1\n"
			+ "# HELP http_requests_total requisições HTTP\n# TYPE http_requests_total counter\n"
			+ "http_requests_total{status=\"200\",method=\"GET\"} " + (5000 + Math.abs(orgao.slug().hashCode()) % 90000) + "\n"
			+ "http_requests_total{status=\"401\",method=\"GET\"} 14\n"
			+ "# HELP process_uptime_seconds tempo no ar\n# TYPE process_uptime_seconds gauge\n"
			+ "process_uptime_seconds " + mundo.uptimeSegundos(orgao.slug()) + "\n"
			+ "# request " + correlacao.requisicao() + "\n";
	}

	String zabbix(Orgao orgao, Correlacao correlacao) {
		return "{\"jsonrpc\":\"2.0\",\"result\":[{\"host\":\"" + mundo.host(orgao, orgao.baseDados())
			+ "\",\"name\":\"" + orgao.suite() + " DB\",\"status\":\"0\",\"available\":\"1\"}],\"id\":1,"
			+ "\"request\":\"" + correlacao.requisicao() + "\"}";
	}

	String nagios(Orgao orgao, Correlacao correlacao) {
		return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" + "<cgi xmlns=\"https://statuse.corp-example.com/nagios/\">"
			+ "<status><host_name>" + mundo.host(orgao, orgao.repo()) + "</host_name><current_state>0</current_state>"
			+ "<plugin_output>OK - " + orgao.suite() + " respondendo</plugin_output></status>"
			+ "<!-- request " + correlacao.requisicao() + " --></cgi>";
	}

	/* ---------------------------------------------------------------- 9. gestão */

	String gerencia(Orgao orgao, Correlacao correlacao) {
		return "{\"api\":\"management/v2\",\"service\":\"" + orgao.repo() + "\",\"version\":\"" + orgao.versao()
			+ "\",\"env\":\"" + orgao.ambiente() + "\",\"namespaces\":[\"" + orgao.repo() + "\",\"infra\",\"jobs\"],"
			+ "\"deployments\":[{\"name\":\"" + orgao.repo() + "\",\"version\":\"" + orgao.versao()
			+ "\",\"replicas\":3,\"ready\":3}],\"request\":\"" + correlacao.requisicao() + "\"}";
	}

	String kubernetes(Orgao orgao, Correlacao correlacao) {
		return "{\"kind\":\"ServiceList\",\"apiVersion\":\"v1\",\"metadata\":{\"resourceVersion\":\""
			+ (400000 + Math.abs(orgao.slug().hashCode()) % 90000) + "\"},\"items\":[{\"metadata\":{\"name\":\""
			+ orgao.repo() + "\",\"namespace\":\"prod\"},\"spec\":{\"type\":\"ClusterIP\",\"ports\":[{\"port\":443}]}},"
			+ "{\"metadata\":{\"name\":\"" + orgao.baseDados() + "\",\"namespace\":\"data\"},\"spec\":{\"type\":\"ClusterIP\","
			+ "\"ports\":[{\"port\":3306}]}}],\"x-request\":\"" + correlacao.requisicao() + "\"}";
	}

	String swagger(Orgao orgao, Correlacao correlacao) {
		return "<!doctype html><html><head><meta charset=\"utf-8\"><title>" + orgao.suite()
			+ " — API</title></head><body><div id=\"swagger-ui\"></div>"
			+ "<script>window.ui = SwaggerUIBundle({url:'/doc/openapi.json',dom_id:'#swagger-ui'});</script>"
			+ "<noscript>Documentação interativa indisponível sem JavaScript. request " + correlacao.requisicao()
			+ "</noscript></body></html>";
	}

	/* ---------------------------------------------------------------- 10. dev */

	String devHealth(Orgao orgao, Correlacao correlacao) {
		return "{\"status\":\"ok\",\"profile\":\"development\",\"app\":\"" + orgao.repo() + "\",\"commit\":\""
			+ idCurto(orgao, "commit") + "\",\"built\":\"" + mundo.dataHoraDoMundo(orgao.slug()) + "\",\"request\":\""
			+ correlacao.requisicao() + "\"}";
	}

	/** Dockerfile, compose e manifesto do projeto de dev: o arquivo de configuração que o scanner baixa. */
	String manifesto(Orgao orgao, Correlacao correlacao) {
		return "# " + orgao.repo() + " (" + orgao.projeto() + ")\n"
			+ "FROM " + orgao.repo() + ":base-1.8\n"
			+ "ENV APP_PROFILE=development\n"
			+ "ENV BUILD=" + idCurto(orgao, "build") + "\n"
			+ "ENV REGISTRY=" + mundo.host(orgao, "registry") + "\n"
			+ "COPY . /app\n"
			+ "WORKDIR /app\n"
			+ "EXPOSE 8080\n"
			+ "CMD [\"run\", \"--profile=development\"]\n"
			+ "# request " + correlacao.requisicao() + "\n";
	}

	String devDebug(Orgao orgao, Correlacao correlacao) {
		return "{\"app\":\"" + orgao.repo() + "\",\"profile\":\"development\",\"flags\":{\"debug\":true,\"trace\":true,"
			+ "\"sql\":false},\"request\":\"" + correlacao.requisicao() + "\"}";
	}

	String devAtivos(Orgao orgao, Correlacao correlacao) {
		return "{\"resources\":[{\"asset\":\"application.css\",\"size\":48211},{\"asset\":\"application.js\","
			+ "\"size\":318904}],\"request\":\"" + correlacao.requisicao() + "\"}";
	}

	String gitConfig(Orgao orgao, Correlacao correlacao) {
		return "[core]\n\trepositoryformatversion = 0\n\tfilemode = true\n\tbare = false\n"
			+ "[remote \"origin\"]\n\turl = git@" + mundo.host(orgao, "git") + ":" + orgao.repo() + ".git\n"
			+ "\tfetch = +refs/heads/*:refs/remotes/origin/*\n[branch \"main\"]\n\tremote = origin\n"
			+ "\tmerge = refs/heads/main\n# request " + correlacao.requisicao() + "\n";
	}

	String robots(Orgao orgao, Correlacao correlacao) {
		return "User-agent: *\nDisallow: /painel/\nDisallow: /gerencia/\nDisallow: /backup/\n"
			+ "Sitemap: https://" + orgao.dominio() + "/sitemap.xml\n# request " + correlacao.requisicao() + "\n";
	}

	String wpJson(Orgao orgao, Correlacao correlacao) {
		return "{\"name\":\"" + orgao.nome() + " — site institucional\",\"description\":\"Legado\","
			+ "\"url\":\"https://" + orgao.dominio() + "\",\"namespaces\":[\"wp/v2\"],\"authentication\":{},"
			+ "\"meta\":{\"request\":\"" + correlacao.requisicao() + "\"}}";
	}

	/* ---------------------------------------------------------------- utilitários */

	private static String idCurto(Orgao orgao, String etiqueta) {
		return TrapCatalog.Hexa.shorten(
			DecoyWorld.sha256((orgao.slug() + "|" + etiqueta).getBytes(java.nio.charset.StandardCharsets.UTF_8)), 4);
	}

	private static String corpoCss() {
		return "body{font-family:-apple-system,Segoe UI,Arial,sans-serif;background:#f4f5f7;margin:0;color:#2b2f36}"
			+ "header{padding:12px 24px;background:#20262e;color:#eef;display:flex;justify-content:space-between}"
			+ "main{max-width:760px;margin:32px auto;padding:0 16px}.m{color:#6b7280;font-size:13px}"
			+ ".cartao{background:#fff;border:1px solid #e1e4e8;border-radius:6px;padding:20px;margin:16px 0}"
			+ "label{display:block;font-size:13px;margin:10px 0 4px;color:#4b5563}"
			+ "input{width:100%;padding:8px;border:1px solid #cfd4da;border-radius:4px;box-sizing:border-box}"
			+ "button{margin-top:14px;padding:8px 16px;background:#2f6fdb;color:#fff;border:0;border-radius:4px}"
			+ "table{width:100%;border-collapse:collapse;font-size:13px}th,td{border-bottom:1px solid #eef;padding:6px 4px;text-align:left}"
			+ ".central{max-width:380px}.central{margin:80px auto}";
	}

	/** O decoy de um acesso a uma rota real: 404 contextualizado, sem diretório nem segredo. */
	String naoEncontrado(Orgao orgao, String caminho, String id) {
		return "<!doctype html><html lang=\"pt-BR\"><head><meta charset=\"utf-8\"><title>404 · "
			+ orgao.suite() + "</title><style>" + corpoCss() + "</style></head><body><main class=\"central\">"
			+ "<div class=\"cartao\"><h1>404</h1><p>O recurso solicitado não existe neste ambiente.</p>"
			+ "<p class=\"m\">" + orgao.nome() + " · " + orgao.suite() + " " + orgao.versao()
			+ " · erro 404 · " + escapa(caminho) + "</p><p class=\"m\" id=\"corr\">id " + escapa(id)
			+ "</p></div></main></body></html>";
	}

	private static String escapa(String texto) {
		return texto == null ? "" : texto.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
			.replace("\"", "&quot;");
	}
}