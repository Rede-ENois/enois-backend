package com.socialcoisa.rede.shared.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * O H2 dos testes tem DDL transacional, entao nunca deixa uma migracao marcada como FAILED (o caso
 * do MariaDB de producao). Por isso a decisao de reparar e testada com o Flyway mockado.
 *
 * <p>Fora dos criticos: o estado FAILED aqui e fabricado, e o "17 - support and terms" aparecia no log
 * como se uma migracao real tivesse falhado. A suite completa continua rodando o teste.</p>
 */
@ExtendWith(MockitoExtension.class)
class FlywayMigrationConfigTests {

	private static final Pattern VERSIONED_MIGRATION = Pattern.compile("^V([0-9]+(?:\\.[0-9]+)?)__.+\\.sql$");

	@Mock
	private Flyway flyway;

	@Mock
	private MigrationInfoService info;

	@Mock
	private MigrationInfo failed;

	@Mock
	private MigrationInfo applied;

	@Mock
	private MigrationInfo stillFailed;

	@Test
	void repairsTheFailedMarkerAndBootsWhenTheMigrationIsApplied() {
		when(flyway.info()).thenReturn(info);
		when(info.all()).thenReturn(new MigrationInfo[] { failed, applied }, new MigrationInfo[] { applied });
		when(failed.getState()).thenReturn(MigrationState.FAILED);
		when(failed.getVersion()).thenReturn(MigrationVersion.fromVersion("17"));
		when(failed.getDescription()).thenReturn("support and terms");
		when(applied.getState()).thenReturn(MigrationState.SUCCESS);

		FlywayMigrationConfig.migrateWithRepair(flyway);

		InOrder order = inOrder(flyway);
		order.verify(flyway).repair();
		order.verify(flyway).migrate();
	}

	@Test
	void refusesToBootWhenTheRepairedMigrationFailsAgain() {
		when(flyway.info()).thenReturn(info);
		when(info.all()).thenReturn(new MigrationInfo[] { failed, applied }, new MigrationInfo[] { stillFailed, applied });
		when(failed.getState()).thenReturn(MigrationState.FAILED);
		when(failed.getVersion()).thenReturn(MigrationVersion.fromVersion("17"));
		when(failed.getDescription()).thenReturn("support and terms");
		when(applied.getState()).thenReturn(MigrationState.SUCCESS);
		when(stillFailed.getState()).thenReturn(MigrationState.FAILED);
		when(stillFailed.getVersion()).thenReturn(MigrationVersion.fromVersion("17"));
		when(stillFailed.getDescription()).thenReturn("support and terms");

		assertThatThrownBy(() -> FlywayMigrationConfig.migrateWithRepair(flyway))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("17 - support and terms")
			.hasMessageContaining("schema antigo");
	}

	@Test
	void refusesToBootWhenTheRepairedMigrationStaysPending() {
		when(flyway.info()).thenReturn(info);
		when(info.all()).thenReturn(new MigrationInfo[] { failed, applied }, new MigrationInfo[] { failed, applied });
		when(failed.getState()).thenReturn(MigrationState.FAILED);
		when(failed.getVersion()).thenReturn(MigrationVersion.fromVersion("17"));
		when(failed.getDescription()).thenReturn("support and terms");
		when(applied.getState()).thenReturn(MigrationState.SUCCESS);

		assertThatThrownBy(() -> FlywayMigrationConfig.migrateWithRepair(flyway))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("17 - support and terms");
	}

	@Test
	void doesNotTouchTheHistoryWhenNothingFailed() {
		when(flyway.info()).thenReturn(info);
		when(info.all()).thenReturn(new MigrationInfo[] { applied });
		when(applied.getState()).thenReturn(MigrationState.SUCCESS);

		FlywayMigrationConfig.migrateWithRepair(flyway);

		verify(flyway, never()).repair();
		verify(flyway).migrate();
	}

	@Test
	void migrationVersionsAreUnique() throws Exception {
		var resource = Objects.requireNonNull(getClass().getClassLoader().getResource("db/migration"));
		Map<String, List<String>> migrationsByVersion;
		try (var paths = Files.list(Path.of(resource.toURI()))) {
			migrationsByVersion = paths
				.map(path -> path.getFileName().toString())
				.map(VERSIONED_MIGRATION::matcher)
				.filter(matcher -> matcher.matches())
				.collect(Collectors.groupingBy(
					matcher -> matcher.group(1),
					TreeMap::new,
					Collectors.mapping(matcher -> matcher.group(), Collectors.toList())));
		}

		var duplicates = migrationsByVersion.entrySet().stream()
			.filter(entry -> entry.getValue().size() > 1)
			.collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

		assertThat(duplicates).as("Flyway migration versions must be unique").isEmpty();
	}

	@Test
	void projectHtmlMigrationDeclaresUnicodeStorageExplicitly() throws Exception {
		var resource = Objects.requireNonNull(
			getClass().getClassLoader().getResource("db/migration/V117__widen_user_projects_html.sql"));
		String sql = Files.readString(Path.of(resource.toURI())).replaceAll("\\s+", " ").toLowerCase();

		assertThat(sql).contains("modify column html longtext character set utf8mb4 collate utf8mb4_unicode_ci");
	}

	@Test
	void atualizaCharsetDoHtmlEmMigracaoNova() throws Exception {
		var resource = getClass().getClassLoader()
			.getResource("db/migration/V287__user_project_html_charset_upgrade.sql");
		assertThat(resource).as("O upgrade de bancos legados exige uma migracao nova").isNotNull();
		String sql = Files.readString(Path.of(resource.toURI()))
			.replaceAll("(?m)^\\s*--.*$", "")
			.replaceAll("\\s+", " ").toLowerCase(java.util.Locale.ROOT);
		assertThat(sql).contains("alter table user_projects modify column html longtext "
			+ "character set utf8mb4 collate utf8mb4_unicode_ci /*! null */");
	}

	@Test
	void projectTextColumnsDeclareUnicodeStorageExplicitly() throws Exception {
		var resource = Objects.requireNonNull(
			getClass().getClassLoader().getResource("db/migration/V237__user_projects_text_utf8mb4.sql"));
		String sql = Files.readString(Path.of(resource.toURI())).replaceAll("\\s+", " ").toLowerCase();

		// Nulidade em comentario executavel: o MariaDB executa, o H2 ignora (ver o comentario da V237).
		assertThat(sql)
			.contains("modify column title varchar(120) character set utf8mb4 collate utf8mb4_unicode_ci /*! not null */")
			.contains("modify column description varchar(500) character set utf8mb4 collate utf8mb4_unicode_ci /*! null */")
			.contains("modify column stack text character set utf8mb4 collate utf8mb4_unicode_ci /*! not null */")
			.contains("modify column repo_url varchar(500) character set utf8mb4 collate utf8mb4_unicode_ci /*! null */")
			.contains("modify column status varchar(40) character set utf8mb4 collate utf8mb4_unicode_ci /*! null */")
			.contains("modify column diary longtext character set utf8mb4 collate utf8mb4_unicode_ci /*! null */");
	}
}
