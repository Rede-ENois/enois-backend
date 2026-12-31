package com.socialcoisa.rede.traducao.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("critico")
class ProseProtectorTests {

	private static final String JAVA = """
		```java
		public class Ola {
			// comentario em portugues que nao pode ser traduzido
			public static void main(String[] args) {
				String texto = "olá mundo";
				System.out.println(texto);
			}
		}
		```""";

	@Test
	void blocoDeCodigoNuncaVaiParaOTradutorESaiIdentico() {
		String original = "Antes do codigo:\n" + JAVA + "\nDepois use `System.out.println(\"oi\")` e veja https://exemplo.com/docs.";
		ProseProtector.ProtectedText protectedText = ProseProtector.protect(original);

		assertThat(protectedText.text())
			.doesNotContain("public class")
			.doesNotContain("comentario em portugues")
			.doesNotContain("System.out.println")
			.doesNotContain("exemplo.com")
			.doesNotContain("```");
		assertThat(protectedText.values()).anyMatch(value -> value.equals(JAVA));
		assertThat(protectedText.values()).contains("`System.out.println(\"oi\")`",
			"https://exemplo.com/docs");

		String translated = protectedText.text().replace("Antes do codigo:", "Before the code:")
			.replace("Depois use", "Then use").replace("e veja", "and see");
		String restored = protectedText.restore(translated);

		assertThat(restored).contains(JAVA);
		assertThat(restored).contains("`System.out.println(\"oi\")`");
		assertThat(restored).contains("https://exemplo.com/docs");
		assertThat(restored).startsWith("Before the code:\n");
	}

	@Test
	void preservaHtmlPreCodeTagsEmEntidades() {
		String original = "<p>Veja <code>var x = 1</code> e <pre>String s = \"oi\";</pre> em &nbsp; @joao #java :feliz:.</p>";
		ProseProtector.ProtectedText protectedText = ProseProtector.protect(original);

		assertThat(protectedText.text())
			.doesNotContain("<code>var x = 1</code>")
			.doesNotContain("<pre>String s = \"oi\";</pre>")
			.doesNotContain("@joao")
			.doesNotContain("#java")
			.doesNotContain(":feliz:")
			.doesNotContain("<p>");
		String restored = protectedText.restore(protectedText.text());
		assertThat(restored).isEqualTo(original);
	}

	@Test
	void protegeMarcadoresDeMarkdownEBlocoSemFechamento() {
		String original = "## Titulo\n\n- item um\n- item dois\n\n**negrito** e ~~riscado~~\n\n```python\nprint('oi')\n";
		ProseProtector.ProtectedText protectedText = ProseProtector.protect(original);
		assertThat(protectedText.text()).doesNotContain("##").doesNotContain("- item").doesNotContain("```")
			.doesNotContain("**").doesNotContain("~~");
		assertThat(protectedText.restore(protectedText.text())).isEqualTo(original);
	}

	@Test
	void protegeTokenLiteralEscritoPeloUsuario() {
		String original = "O valor [[[7]]] aparece no texto e em `x`.";
		ProseProtector.ProtectedText protectedText = ProseProtector.protect(original);

		assertThat(protectedText.text()).doesNotContain("[[[7]]]").contains("[[[0]]]");
		assertThat(protectedText.restore(protectedText.text())).isEqualTo(original);
	}

	@Test
	void recusaTraducaoQuePerdeuOuDuplicouToken() {
		ProseProtector.ProtectedText protectedText = ProseProtector.protect("Use `x` e `y`.");
		assertThatThrownBy(() -> protectedText.restore("Use [[[0]]] e nada."))
			.isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> protectedText.restore("Use [[[0]]] e [[[0]]]."))
			.isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> protectedText.restore("Use [[[0]]] e [[[9]]]."))
			.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void aceitaTokensReordenadosPeloMotor() {
		ProseProtector.ProtectedText protectedText = ProseProtector.protect("A `um` B `dois` C");
		String translated = "X [[[1]]] Y [[[0]]]";
		assertThat(protectedText.restore(translated)).isEqualTo("X `dois` Y `um`");
	}

	@Test
	void textoSoComCodigoNaoTemProsaTraduzivel() {
		ProseProtector.ProtectedText protectedText = ProseProtector.protect(JAVA);
		assertThat(ProseProtector.hasTranslatableProse(protectedText.text())).isFalse();
		ProseProtector.ProtectedText prose = ProseProtector.protect("Oi " + JAVA);
		assertThat(ProseProtector.hasTranslatableProse(prose.text())).isTrue();
	}
}
