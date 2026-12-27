package com.socialcoisa.rede.importresume;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.importlinkedin.LinkedinImportService;

/**
 * Custo da leitura de contatos do curriculo.
 *
 * Os regexes de e-mail, link e "X anos de experiencia" rodam sobre texto que a pessoa sobe. Um
 * quantificador aninhado sobre a mesma sequencia de caracteres resolve o trabalho em tempo
 * quadratico: o resultado sai certo, so demora — e a thread da requisicao fica presa. Estes casos
 * travam o custo: uma entrada hostil precisa terminar em tempo constante.
 */
class ResumeImportCostTests {

	private static final Duration LIMITE = Duration.ofSeconds(2);
	private static final int TAMANHO = 60_000;

	private final ResumeImportService service = new ResumeImportService(new LinkedinImportService());

	private static String repetir(String trecho, int vezes) {
		return trecho.repeat(vezes);
	}

	@Test
	void emailSemArrobaTerminaRapido() {
		String texto = repetir("+", TAMANHO);
		assertTimeoutPreemptively(LIMITE, () -> service.extractContact(texto));
	}

	@Test
	void emailComDominioSemPontoTerminaRapido() {
		String texto = "a@" + repetir("-", TAMANHO);
		assertTimeoutPreemptively(LIMITE, () -> service.extractContact(texto));
	}

	@Test
	void linkComPontuacaoNoFimTerminaRapido() {
		String texto = "https://example.test/" + repetir(")", TAMANHO);
		assertTimeoutPreemptively(LIMITE, () -> service.extractContact(texto));
	}

	@Test
	void anosComMuitosEspacosTerminaRapido() {
		String texto = "5" + repetir(" ", TAMANHO) + "anos de experiencia";
		assertTimeoutPreemptively(LIMITE, () -> service.yearsOfExperience(texto));
	}

	@Test
	void anosComPlusesEEspacosTerminaRapido() {
		String texto = "5" + repetir(" +", TAMANHO / 2) + "anos de experiencia";
		assertTimeoutPreemptively(LIMITE, () -> service.yearsOfExperience(texto));
	}

	@Test
	void contatosContinuamSendoExtraidos() {
		var encontrados = service.extractContact(
			"Ana\nana.souza@mail.com\n(11) 98765-4321\nhttps://www.linkedin.com/in/anasouza.\n5 anos de experiência");
		assertThat(encontrados.get("email")).isEqualTo("ana.souza@mail.com");
		assertThat(encontrados.get("phone")).contains("98765");
		assertThat(encontrados.get("link")).isEqualTo("https://www.linkedin.com/in/anasouza");
		assertThat(service.yearsOfExperience("3+ anos de experiência")).isEqualTo("3");
		assertThat(service.yearsOfExperience("5   anos de experiencia")).isEqualTo("5");
		assertThat(service.extractContact("Contato: ana@mail.com. Fim").get("email")).isEqualTo("ana@mail.com");
		assertThat(service.extractContact("(ana@mail.com)").get("email")).isEqualTo("ana@mail.com");
		assertThat(service.extractContact("x@y sem dominio").get("email")).isNull();
	}
}
