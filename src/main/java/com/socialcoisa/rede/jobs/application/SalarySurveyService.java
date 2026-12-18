package com.socialcoisa.rede.jobs.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.corporate.application.CorporateProfileService;
import com.socialcoisa.rede.jobs.application.port.out.SalarySurveyRepository;
import com.socialcoisa.rede.jobs.domain.JobTaxonomy;
import com.socialcoisa.rede.jobs.domain.SalarySurveyAnswer;
import com.socialcoisa.rede.shared.security.ActionThrottle;
import com.socialcoisa.rede.shared.text.PlainText;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Régua contínua de cargos e salários (#1402): o questionário fica aberto para sempre, cada pessoa
 * com perfil profissional ativo responde uma vez (cargo, senioridade, salário mensal e a data de
 * referência do salário) e pode atualizar; o relatório mensal agrega as respostas por cargo e
 * senioridade.
 *
 * <p>O relatório nunca mostra uma faixa tirada de menos de {@link #MIN_RESPONSES} respostas: com uma
 * ou duas pessoas, a "média do mercado" seria o salário de alguém identificável.
 */
@Service
public class SalarySurveyService {

	/** Abaixo disso o recorte não entra no relatório — nem o número, para não isolar ninguém. */
	public static final int MIN_RESPONSES = 3;
	/** Salário mensal aceito, em faíscas: de 1 até 100 mil. */
	public static final long MIN_SALARY = 1;
	public static final long MAX_SALARY = 100_000;
	private static final ZoneId SAO_PAULO = ZoneId.of("America/Sao_Paulo");

	private final SalarySurveyRepository repository;
	private final CorporateProfileService corporateProfiles;
	private final ActionThrottle throttle;
	private final Clock clock;

	SalarySurveyService(SalarySurveyRepository repository, CorporateProfileService corporateProfiles,
			ActionThrottle throttle, Clock clock) {
		this.repository = repository;
		this.corporateProfiles = corporateProfiles;
		this.throttle = throttle;
		this.clock = clock;
	}

	/** O que quem está respondendo vê: a própria resposta (se já respondeu) e o tamanho da régua. */
	public record OwnAnswer(String role, String level, long salaryMf, LocalDate referenceAt, Instant updatedAt) {
	}

	public record MyState(OwnAnswer answer, long total) {
	}

	public record NewAnswer(String role, String level, long salary, LocalDate referenceAt) {
	}

	public record ReportRow(String role, String level, int responses, long minSalaryMf, long medianaMf,
			long maxSalaryMf) {
	}

	/** Um mês de respostas: o período, as linhas por cargo e o total do período. */
	public record MonthlyReport(int year, int month, int responses, List<ReportRow> rows) {
	}

	public MyState mine(String userId) {
		requireProfessional(userId);
		return new MyState(repository.findByUser(userId).map(SalarySurveyService::own).orElse(null),
			repository.count());
	}

	/** Responde ou atualiza: a régua guarda a resposta de hoje, e a janela de 24 h evita bate-volta. */
	@Transactional
	public MyState submit(String userId, NewAnswer body) {
		requireProfessional(userId);
		if (body == null) {
			throw new ApiException(400, "BAD_REQUEST", "Informe o cargo, a senioridade, o salário e a data de referência.");
		}
		String role = body.role() == null ? null : PlainText.defuse(body.role().trim());
		if (role == null || role.length() < 2) {
			throw new ApiException(400, "INVALID_ROLE", "Diga o cargo em pelo menos duas letras.");
		}
		if (role.length() > SalarySurveyAnswer.MAX_ROLE_CHARS) {
			throw new ApiException(400, "FIELD_TOO_LONG",
				"O cargo pode ter no máximo " + SalarySurveyAnswer.MAX_ROLE_CHARS + " caracteres.");
		}
		String level = SalarySurveyAnswer.levelCode(body.level());
		if (level == null) {
			throw new ApiException(400, "INVALID_LEVEL", "A senioridade é uma destas: " + String.join(", ",
				JobTaxonomy.LEVELS) + ".");
		}
		if (body.salary() < MIN_SALARY || body.salary() > MAX_SALARY) {
			throw new ApiException(400, "INVALID_SALARY",
				"O salário mensal vai de " + MIN_SALARY + " a " + MAX_SALARY + " faíscas.");
		}
		LocalDate today = LocalDate.now(clock.withZone(SAO_PAULO));
		if (body.referenceAt() == null) {
			throw new ApiException(400, "INVALID_REFERENCE_DATE", "Informe a data de referência do salário.");
		}
		if (body.referenceAt().isAfter(today)) {
			throw new ApiException(400, "INVALID_REFERENCE_DATE", "A data de referência não pode ser no futuro.");
		}
		throttle.exigePermitido("salary-survey", userId, 10, Duration.ofHours(24));
		Instant now = clock.instant();
		Instant createdAt = repository.findByUser(userId).map(SalarySurveyAnswer::createdAt).orElse(now);
		repository.save(SalarySurveyAnswer.submit(userId, role, level, body.salary() * 1000L, body.referenceAt(),
			now, createdAt));
		return new MyState(new OwnAnswer(role, level, body.salary() * 1000L, body.referenceAt(), now),
			repository.count());
	}

	/** O relatório do mês (o atual quando não se pede outro): por cargo e senioridade. Abaixo do mínimo,
	 *  a linha não aparece — nem a quantidade. */
	public MonthlyReport report(Integer year, Integer month) {
		YearMonth period = (year == null || month == null) ? YearMonth.now(clock.withZone(SAO_PAULO))
			: YearMonth.of(year, month);
		if (period.isAfter(YearMonth.now(clock.withZone(SAO_PAULO)))) {
			throw new ApiException(400, "INVALID_PERIOD", "Esse mês ainda não terminou.");
		}
		List<SalarySurveyAnswer> answers = repository.byReferenceBetween(period.atDay(1), period.atEndOfMonth());
		// Agrupa pelo cargo sem diferenciar maiúsculas, guardando o cargo como foi escrito.
		Map<String, List<SalarySurveyAnswer>> byRole = new TreeMap<>();
		answers.forEach(answer -> byRole.computeIfAbsent(key(answer.role()), k -> new ArrayList<>()).add(answer));
		List<ReportRow> rows = new ArrayList<>();
		for (List<SalarySurveyAnswer> sameRole : byRole.values()) {
			String role = sameRole.getFirst().role();
			if (sameRole.size() >= MIN_RESPONSES) {
				rows.add(row(role, "ALL", sameRole));
			}
			Map<String, List<SalarySurveyAnswer>> byLevel = new TreeMap<>();
			sameRole.forEach(answer -> byLevel.computeIfAbsent(answer.level(), k -> new ArrayList<>()).add(answer));
			for (Map.Entry<String, List<SalarySurveyAnswer>> level : byLevel.entrySet()) {
				if (level.getValue().size() >= MIN_RESPONSES) {
					rows.add(row(role, level.getKey(), level.getValue()));
				}
			}
		}
		// Por cargo: "ALL" antes das senioridades, que vêm em ordem alfabética.
		rows.sort(Comparator.comparing(ReportRow::role)
			.thenComparing(row -> "ALL".equals(row.level()) ? "" : row.level()));
		return new MonthlyReport(period.getYear(), period.getMonthValue(), answers.size(), rows);
	}

	/** Todas as respostas do período, só quem lê o próprio (a pessoa vê a lista e reconhece a dela). */
	public List<OwnAnswer> answersOfMonth(Integer year, Integer month) {
		YearMonth period = (year == null || month == null) ? YearMonth.now(clock.withZone(SAO_PAULO))
			: YearMonth.of(year, month);
		return repository.byReferenceBetween(period.atDay(1), period.atEndOfMonth()).stream()
			.sorted(Comparator.comparing(SalarySurveyAnswer::updatedAt).reversed())
			.map(SalarySurveyService::own)
			.toList();
	}

	private static ReportRow row(String role, String level, List<SalarySurveyAnswer> answers) {
		long[] salaries = answers.stream().mapToLong(SalarySurveyAnswer::salaryMf).sorted().toArray();
		return new ReportRow(role, level, salaries.length, salaries[0], median(salaries), salaries[salaries.length - 1]);
	}

	/** Mediana: o meio quando é ímpar, a média dos dois do meio quando é par. */
	static long median(long[] sorted) {
		int n = sorted.length;
		if (n == 0) {
			return 0;
		}
		return n % 2 == 1 ? sorted[n / 2] : (sorted[n / 2 - 1] + sorted[n / 2]) / 2;
	}

	private static String key(String role) {
		return role.toLowerCase(Locale.ROOT);
	}

	private static OwnAnswer own(SalarySurveyAnswer answer) {
		return new OwnAnswer(answer.role(), answer.level(), answer.salaryMf(), answer.referenceAt(),
			answer.updatedAt());
	}

	private void requireProfessional(String userId) {
		corporateProfiles.requireActive(userId);
	}
}
