package com.socialcoisa.rede.shared.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Properties;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * O frescor de cada vitrine, lido pelo MESMO arquivo de configuração que roda em produção.
 *
 * <p>A suíte troca os TTL por 1 ms (`src/test/resources/application.properties`) para a base H2
 * compartilhada não servir a um teste o dado de outro — o comportamento do cache tem teste próprio,
 * com TTL controlado. Por isso a regra de negócio do TTL é conferida aqui, no
 * `src/main/resources/application.properties`, que é o arquivo do deploy.</p>
 *
 * <p>O número de cada categoria não é gosto: ele é consequência de quem derruba a entrada na
 * escrita. Este teste fixa as duas pontas:</p>
 * <ul>
 * <li>as vitrines com invalidador direto (perfil, ranking, comunidades, eventos) têm TTL
 * declarado, não herdam o padrão por acidente;</li>
 * <li>a vitrine sem invalidador para o caminho que interessa (vagas, cuja listagem não filtra
 * sanção) permanece curta — subir sem a invalidação vira bug de produto;</li>
 * <li>a justificativa em {@link CacheProperties} e o valor do arquivo contam a mesma história.</li>
 * </ul>
 *
 * <p>Se um dia a vitrine de vagas passar a filtrar sanção e a punição derrubá-la, este teste é o
 * lugar onde o número muda — junto com o comentário em {@link CacheProperties}.</p>
 */
@Tag("critico")
class CacheTtlContractTests {

	private static final Duration MINUTO = Duration.ofMinutes(1);

	private static Properties producao() throws IOException {
		Properties properties = new Properties();
		// target/classes e anterior a target/test-classes no classpath: o caminho explicito evita
		// ler o arquivo de teste (com os TTL de 1 ms) no lugar do arquivo do deploy.
		try (InputStream arquivo = new java.io.FileInputStream(
				java.nio.file.Path.of("src", "main", "resources", "application.properties").toFile())) {
			assertThat(arquivo).as("application.properties do jar").isNotNull();
			properties.load(arquivo);
		}
		return properties;
	}

	/** Valor literal da propriedade; o placeholder do arquivo tem o padrão depois de {@code :}. */
	private static Duration ttl(Properties properties, String categoria) {
		String bruto = properties.getProperty("rede.cache." + categoria + ".ttl");
		assertThat(bruto).as("rede.cache.%s.ttl declarado", categoria).isNotNull();
		String valor = bruto.startsWith("${") ? bruto.substring(bruto.indexOf(':') + 1, bruto.length() - 1) : bruto;
		// A mesma sintaxe aceita pelo Spring para `Duration` (`45s`, `2m`): o que o deploy lê.
		return org.springframework.boot.convert.DurationStyle.detectAndParse(valor);
	}

	@Test
	void o_perfil_publico_e_o_mais_longo_por_ter_invalidador_por_chave() throws IOException {
		Duration ttl = ttl(producao(), "public-profiles");
		assertThat(ttl).isEqualTo(Duration.ofMinutes(2));
		assertThat(ttl).isGreaterThan(MINUTO);
	}

	@Test
	void o_ranking_e_curto_porque_cadastro_e_punicao_nao_passam_pelo_invalidador() throws IOException {
		Duration ttl = ttl(producao(), "public-ranking");
		assertThat(ttl).isEqualTo(Duration.ofSeconds(60));
		assertThat(ttl).isLessThanOrEqualTo(MINUTO);
	}

	@Test
	void comunidades_e_eventos_tem_invalidador_direto_e_ttl_intermediario() throws IOException {
		Properties producao = producao();
		assertThat(ttl(producao, "communities")).isEqualTo(Duration.ofSeconds(45));
		assertThat(ttl(producao, "events")).isEqualTo(Duration.ofSeconds(45));
	}

	@Test
	void vagas_continuam_no_piso_porque_a_lacuna_de_sancao_nao_foi_fechada() throws IOException {
		Properties producao = producao();
		Duration vagas = ttl(producao, "jobs");
		assertThat(vagas).isEqualTo(CacheProperties.DEFAULT_DYNAMIC_TTL);
		assertThat(vagas).isLessThan(ttl(producao, "public-ranking"));
	}

	@Test
	void a_classe_de_padrao_nao_subiu_com_as_categorias() throws IOException {
		// O padrão dinâmico é o piso do que não tem invalidador: se ele subir junto com as
		// categorias que têm, a lacuna de vagas sobe sem ninguém decidir.
		assertThat(CacheProperties.DEFAULT_DYNAMIC_TTL).isEqualTo(Duration.ofSeconds(20));
		assertThat(new CacheProperties().getJobs().getTtl()).isEqualTo(Duration.ofSeconds(20));
	}
}