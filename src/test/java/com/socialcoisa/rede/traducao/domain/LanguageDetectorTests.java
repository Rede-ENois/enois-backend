package com.socialcoisa.rede.traducao.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("critico")
class LanguageDetectorTests {

	@Test
	void reconhecePortuguesInglesEEspanhol() {
		assertThat(LanguageDetector.detect("Bom dia, gente! Hoje vamos falar sobre programação em Java."))
			.isEqualTo("pt-BR");
		assertThat(LanguageDetector.detect("Good morning everyone! Today we will talk about Java programming."))
			.isEqualTo("en");
		assertThat(LanguageDetector.detect("Buenos días a todos! Hoy vamos a hablar sobre programación en Java."))
			.isEqualTo("es");
		assertThat(LanguageDetector.detect("Hello")).isEqualTo("en");
		assertThat(LanguageDetector.detect("Hola")).isEqualTo("es");
		assertThat(LanguageDetector.detect("Olá")).isEqualTo("pt-BR");
	}

	@Test
	void ignoraCodigoUrlsMencoesEHtml() {
		String tutorial = """
			```java
			// Good morning, the user will call this function
			public String ola() { return "Hello, world"; }
			```
			Veja o exemplo em https://exemplo.com/the-guide e obrigado, @maria.
			""";
		assertThat(LanguageDetector.detect(tutorial)).isEqualTo("pt-BR");
		assertThat(LanguageDetector.detect("```java\npublic class Hello { String x = \"the\"; }\n```"))
			.isEqualTo(LanguageDetector.UNDETERMINED);
		assertThat(LanguageDetector.detect("<p>hello world the and you</p>")).isEqualTo("en");
	}

	@Test
	void textoVazioOuSemSinalSuficienteFicaIndeterminado() {
		assertThat(LanguageDetector.detect(null)).isEqualTo("und");
		assertThat(LanguageDetector.detect("   ")).isEqualTo("und");
		assertThat(LanguageDetector.detect("Java 21")).isEqualTo("und");
		assertThat(LanguageDetector.detect("ok")).isEqualTo("und");
	}
}
