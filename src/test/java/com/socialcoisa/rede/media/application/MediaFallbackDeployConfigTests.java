package com.socialcoisa.rede.media.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

/**
 * O fallback publico de imagem (GitHub public-assets) so funciona quando o deploy repassa as
 * variaveis ao container; sem isso o backend sobe com o default (desligado) e ninguem percebe.
 * O token nunca aparece no arquivo: o workflow so referencia o nome do secret.
 */
class MediaFallbackDeployConfigTests {

	private static final Path WORKFLOW = Path.of(".github/workflows/build-and-push.yml");

	@Test
	void deployDaQaRepassaOBlocoDeFallbackAoContainer() throws IOException {
		String workflow = Files.readString(WORKFLOW);
		String qa = entre(workflow, "deploy-qa:", "deploy-prod:");

		assertThat(qa).contains("REDE_MEDIA_FALLBACK_GITHUB_TOKEN: ${{ secrets.REDE_MEDIA_FALLBACK_GITHUB_TOKEN }}");
		assertThat(qa).contains("REDE_MEDIA_FALLBACK_GITHUB_ENABLED: ${{ secrets.REDE_MEDIA_FALLBACK_GITHUB_TOKEN != '' && 'true' || 'false' }}");
		assertThat(qa).contains("\"REDE_MEDIA_FALLBACK_GITHUB_ENABLED=\" + os.environ.get(\"REDE_MEDIA_FALLBACK_GITHUB_ENABLED\", \"false\")");
		assertThat(qa).contains("\"REDE_MEDIA_FALLBACK_GITHUB_TOKEN=\" + os.environ.get(\"REDE_MEDIA_FALLBACK_GITHUB_TOKEN\", \"\")");
		assertThat(qa).contains("\"REDE_MEDIA_FALLBACK_GITHUB_REPO=Rede-ENois/public-assets\"");
	}

	@Test
	void deployDeProducaoRepassaOBlocoDeFallbackAoContainer() throws IOException {
		String workflow = Files.readString(WORKFLOW);
		String prod = workflow.substring(workflow.indexOf("deploy-prod:"));

		assertThat(prod).contains("REDE_MEDIA_FALLBACK_GITHUB_TOKEN: ${{ secrets.REDE_MEDIA_FALLBACK_GITHUB_TOKEN }}");
		assertThat(prod).contains("REDE_MEDIA_FALLBACK_GITHUB_ENABLED: ${{ secrets.REDE_MEDIA_FALLBACK_GITHUB_TOKEN != '' && 'true' || 'false' }}");
		// O compose usa marcador; o token e opcional (cai em "" sem o secret) e o enabled nunca
		// fica sem valor.
		assertThat(prod).contains("REDE_MEDIA_FALLBACK_GITHUB_TOKEN: __VARIAVEL:REDE_MEDIA_FALLBACK_GITHUB_TOKEN:-=__");
		assertThat(prod).contains("REDE_MEDIA_FALLBACK_GITHUB_ENABLED: __VARIAVEL:REDE_MEDIA_FALLBACK_GITHUB_ENABLED__");
		assertThat(prod).contains("REDE_MEDIA_FALLBACK_GITHUB_REPO: Rede-ENois/public-assets");
	}

	@Test
	void workflowNaoCarregaTokenLiteral() throws IOException {
		assertThat(Files.readString(WORKFLOW)).doesNotContainPattern("ghp_[A-Za-z0-9]{20,}")
			.doesNotContainPattern("github_pat_[A-Za-z0-9_]{20,}");
	}

	private static String entre(String texto, String inicio, String fim) {
		int a = texto.indexOf(inicio);
		int b = texto.indexOf(fim);
		assertThat(a).as("inicio do bloco %s", inicio).isGreaterThanOrEqualTo(0);
		assertThat(b).as("fim do bloco %s", fim).isGreaterThan(a);
		return texto.substring(a, b);
	}
}
