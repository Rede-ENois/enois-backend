package com.socialcoisa.rede.media.adapters.out.storage;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import org.springframework.stereotype.Component;

/**
 * Transporte HTTP do fallback publico (GitHub/Contents e leitura do CDN).
 *
 * <p>Existe como bean separado so para os testes poderem apontar para um GitHub falso local sem
 * tocar na configuracao de rede do resto do processo: nenhum codigo de producao muda de
 * comportamento.</p>
 */
@Component
public class GitHubFallbackTransport {

	private final HttpClient http;

	public GitHubFallbackTransport() {
		this(HttpClient.newBuilder().build());
	}

	GitHubFallbackTransport(HttpClient http) {
		this.http = http;
	}

	public HttpResponse<String> sendString(HttpRequest request) throws IOException, InterruptedException {
		return http.send(request, HttpResponse.BodyHandlers.ofString());
	}

	public HttpResponse<byte[]> sendBytes(HttpRequest request) throws IOException, InterruptedException {
		return http.send(request, HttpResponse.BodyHandlers.ofByteArray());
	}

	HttpRequest.Builder request(URI uri, Duration timeout) {
		return HttpRequest.newBuilder(uri).timeout(timeout);
	}
}
