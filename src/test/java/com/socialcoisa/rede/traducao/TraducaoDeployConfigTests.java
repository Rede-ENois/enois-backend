package com.socialcoisa.rede.traducao;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Ativar a traducao no deploy exige o motor ligado e a URL exata do servico na enois-node3. Sem
 * o enable o endpoint responde 503; com a URL errada toda traducao nova falha em 502.
 */
@Tag("critico")
class TraducaoDeployConfigTests {

	private static final Path WORKFLOW = Path.of(".github/workflows/build-and-push.yml");
	private static final String URL_QA = "\"LIBRETRANSLATE_URL=https://meet.enois.ia.br/libretranslate\"";
	private static final String URL_PROD = "LIBRETRANSLATE_URL: https://meet.enois.ia.br/libretranslate";

	@Test
	void deployDaQaApontaParaOMotorNoNode3() throws IOException {
		String qa = entre(Files.readString(WORKFLOW), "deploy-qa:", "deploy-prod:");

		assertThat(qa).contains("\"REDE_TRADUCAO_ENABLED=true\"");
		assertThat(qa).contains(URL_QA);
	}

	@Test
	void deployDeProducaoApontaParaOMotorNoNode3() throws IOException {
		String workflow = Files.readString(WORKFLOW);
		String prod = workflow.substring(workflow.indexOf("deploy-prod:"));

		assertThat(prod).contains("REDE_TRADUCAO_ENABLED: \"true\"");
		assertThat(prod).contains(URL_PROD);
	}

	private static String entre(String texto, String inicio, String fim) {
		int a = texto.indexOf(inicio);
		int b = texto.indexOf(fim);
		assertThat(a).as("inicio do bloco %s", inicio).isGreaterThanOrEqualTo(0);
		assertThat(b).as("fim do bloco %s", fim).isGreaterThan(a);
		return texto.substring(a, b);
	}
}
