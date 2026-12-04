package com.socialcoisa.rede.network.adapters.in.web;

import java.util.LinkedHashMap;
import java.util.Map;

import com.socialcoisa.rede.network.application.SigV4Verifier;
import com.socialcoisa.rede.network.domain.S3Credential;

import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.PREFIX;
import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.REGION;

/**
 * Monta o documento da URL pré-assinada: o caminho codificado, os parâmetros do escopo e a
 * assinatura do SigV4.
 *
 * <p>Sai do controller porque a URL tem uma regra própria e fácil de quebrar: o texto que se
 * <b>assina</b> e o texto que se <b>emite</b> são camadas diferentes, e misturar as duas produz uma
 * URL recém-emitida que não abre.</p>
 */
final class S3Presign {

	private S3Presign() {
	}

	static Map<String, Object> assinar(S3Credential credential, String secret, String bucket, String key,
			String verbo, long expires, String amzDate, String hostComPedido, String scheme,
			java.time.Instant emitidoEm) {
		String dateStamp = amzDate.substring(0, 8);
		// O `host` que o cliente mandou já pode trazer o prefixo da instalação (`s3.enois.ia.br/s3`):
		// concatenar outro daria `/s3/s3/bucket`. Um só `PREFIX` na URL, e o host sem ele.
		String hostBase = hostComPedido.endsWith(PREFIX)
			? hostComPedido.substring(0, hostComPedido.length() - PREFIX.length())
			: hostComPedido;
		// A assinatura usa o `Host` que o portador mandará ao usar a URL — sem o prefixo do gateway:
		// o `PREFIX` é da instalação, não do protocolo, e entra só na URL como caminho.
		String hostAssinado = hostBase;
		// O caminho assinado é o da URL que vai sair: cada segmento codificado como o `uriEncode`
		// aplica (e como o `canonicalUri` do verificador recodifica). Assinar a chave CRUA fazia uma
		// chave com espaço ou acento emitir uma URL cuja assinatura não era a dela — e o portador
		// recebia 403 numa URL recém-emitida.
		StringBuilder pathCodificado = new StringBuilder("/").append(SigV4Verifier.uriEncode(bucket));
		for (String segment : key.split("/")) {
			pathCodificado.append('/').append(SigV4Verifier.uriEncode(segment));
		}
		String path = pathCodificado.toString();

		// Os parâmetros da URL: datas e escopo, na forma que a AWS usa. `X-Amz-Credential` leva
		// `/`, codificado duas vezes porque é dado DENTRO de um parâmetro.
		Map<String, String> query = new LinkedHashMap<>();
		query.put("X-Amz-Algorithm", "AWS4-HMAC-SHA256");
		query.put("X-Amz-Credential", credential.accessKey() + "/" + dateStamp + "/" + REGION + "/s3/aws4_request");
		query.put("X-Amz-Date", amzDate);
		query.put("X-Amz-Expires", String.valueOf(expires));
		query.put("X-Amz-SignedHeaders", "host");
		Map<String, String> headers = Map.of("host", hostAssinado, "x-amz-date", amzDate,
			"x-amz-content-sha256", "UNSIGNED-PAYLOAD");
		var assinado = new SigV4Verifier.Request(verbo, path, query, headers, "UNSIGNED-PAYLOAD");
		var parsed = new SigV4Verifier.Parsed(credential.accessKey(), REGION, "s3", "host", "");
		String signature = SigV4Verifier.signature(assinado, parsed, secret, dateStamp);

		StringBuilder url = new StringBuilder(scheme).append("://").append(hostBase).append(PREFIX)
			.append('/').append(SigV4Verifier.uriEncode(bucket).replace("%2F", "/"));
		for (String segment : key.split("/")) {
			url.append('/').append(SigV4Verifier.uriEncode(segment));
		}
		url.append("?X-Amz-Algorithm=AWS4-HMAC-SHA256")
			// O valor vai no texto em que ELE É ASSINADO: `X-Amz-Credential` com `/`, porque o texto de
			// URL é uma camada acima da assinatura. Escapar aqui (`%2F` ou de novo `%252F`) faz o gateway
			// ver um valor diferente do assinado — e a URL emitida não abre.
			.append("&X-Amz-Credential=").append(query.get("X-Amz-Credential"))
			.append("&X-Amz-Date=").append(amzDate)
			.append("&X-Amz-Expires=").append(expires)
			.append("&X-Amz-SignedHeaders=host")
			.append("&X-Amz-Signature=").append(signature);
		return Map.of("url", url.toString(), "method", verbo,
			"expiresIn", expires,
			"expiresAt", emitidoEm.plusSeconds(expires).toString());
	}

}