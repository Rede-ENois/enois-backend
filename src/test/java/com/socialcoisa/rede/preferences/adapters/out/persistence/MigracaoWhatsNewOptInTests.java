package com.socialcoisa.rede.preferences.adapters.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/** A V421 desliga o changelog automático para todas as contas existentes e para as novas. */
class MigracaoWhatsNewOptInTests {

	@Test
	void migracaoDesligaNovidadeParaTodasAsContas() throws Exception {
		var fonte = new DriverManagerDataSource(
			"jdbc:h2:mem:whats_new_opt_in_" + UUID.randomUUID() + ";MODE=MySQL", "sa", "");
		try (var conexao = fonte.getConnection()) {
			var jdbc = new JdbcTemplate(fonte);
			jdbc.execute("""
				create table user_preferences (
				user_id varchar(255) primary key, whats_new_enabled boolean not null default true)""");
			jdbc.update("insert into user_preferences (user_id, whats_new_enabled) values ('ligado', true), ('desligado', false)");

			ScriptUtils.executeSqlScript(conexao, new FileSystemResource(
				"src/main/resources/db/migration/V421__whats_new_opt_in.sql"));

			assertThat(jdbc.queryForList("select whats_new_enabled from user_preferences"))
				.allSatisfy(row -> assertThat(row.get("WHATS_NEW_ENABLED")).isEqualTo(false));

			jdbc.update("insert into user_preferences (user_id) values ('novo')");
			assertThat(jdbc.queryForObject(
				"select whats_new_enabled from user_preferences where user_id = 'novo'", Boolean.class))
				.isFalse();
		}
	}
}
