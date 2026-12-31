package com.socialcoisa.rede.traducao.adapters.out;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/** A V427 é aditiva: contas antigas ganham o padrão desligado e o catálogo de traduções existe. */
@Tag("critico")
class MigracaoTraducaoTests {

	@Test
	void adicionaPreferenciasECatalogoSemPerderDados() throws Exception {
		var fonte = new DriverManagerDataSource(
			"jdbc:h2:mem:traducao_migration_" + UUID.randomUUID() + ";MODE=MySQL", "sa", "");
		try (var conexao = fonte.getConnection()) {
			var jdbc = new JdbcTemplate(fonte);
			jdbc.execute("""
				create table user_preferences (
				user_id varchar(255) primary key, theme_id varchar(64))""");
			jdbc.update("insert into user_preferences (user_id, theme_id) values ('antiga', 'terminal')");

			ScriptUtils.executeSqlScript(conexao, new FileSystemResource(
				"src/main/resources/db/migration/V427__traducao_posts.sql"));

			assertThat(jdbc.queryForMap("select theme_id, preferred_locale, auto_translate_posts "
				+ "from user_preferences where user_id = 'antiga'"))
				.containsEntry("THEME_ID", "terminal")
				.containsEntry("PREFERRED_LOCALE", null)
				.containsEntry("AUTO_TRANSLATE_POSTS", false);

			jdbc.update("insert into user_preferences (user_id) values ('nova')");
			assertThat(jdbc.queryForObject(
				"select auto_translate_posts from user_preferences where user_id = 'nova'", Boolean.class))
				.isFalse();

			jdbc.update("""
				insert into content_translations
				(id, content_type, content_id, target_language, content_hash, source_language,
				 translated_content, translated_article_body, created_at)
				values ('t1', 'POST', 'p1', 'pt-BR', 'h1', 'en', 'Olá', null, ?)
				""", Timestamp.from(Instant.now()));
			assertThat(jdbc.queryForObject("select translated_content from content_translations where id = 't1'",
				String.class)).isEqualTo("Olá");
		}
	}
}
