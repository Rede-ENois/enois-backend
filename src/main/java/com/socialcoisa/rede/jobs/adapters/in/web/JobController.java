package com.socialcoisa.rede.jobs.adapters.in.web;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.idempotency.application.CommandResponse;
import com.socialcoisa.rede.idempotency.application.IdempotencyApplicationService;
import com.socialcoisa.rede.jobs.application.JobService;
import com.socialcoisa.rede.jobs.application.port.out.CompanyDirectoryReader;
import com.socialcoisa.rede.jobs.application.port.out.ExternalJobRepository;
import com.socialcoisa.rede.jobs.domain.ExternalJob;
import com.socialcoisa.rede.jobs.domain.Job;
import com.socialcoisa.rede.profile.application.NameStyleView;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;
import com.socialcoisa.rede.shared.web.CursorCodec;
import com.socialcoisa.rede.shared.web.PageResponse;
import com.socialcoisa.rede.shared.web.StatusResponse;

/**
 * A vaga em si: cadastro, edição, busca, favoritas, encerramento, prazo e as vagas externas
 * (agregadores e as cadastradas à mão).
 *
 * <p>Mesma superfície de {@code /jobs/**}; arquivo próprio porque o antigo {@code
 * JobContractController} acumulava a vaga com o lado do candidato (candidatura, feedback e
 * "minhas candidaturas"), agora em {@link JobApplicationController}. As rotas, os corpos e as
 * respostas são os mesmos — só o dono de cada uma mudou de arquivo.</p>
 */
@RestController
@RequestMapping("/jobs")
class JobController {

	private final IdempotencyApplicationService idempotency;
	private final CurrentUserResolver currentUserResolver;
	private final JobService jobService;
	private final CursorCodec cursorCodec;
	private final com.socialcoisa.rede.profile.application.port.out.UserProfileRepository userProfileRepository;
	private final com.socialcoisa.rede.profile.application.ReputationService reputationService;
	private final ExternalJobRepository externalJobRepository;
	private final com.socialcoisa.rede.jobs.application.port.out.CompanyDirectoryReader companyDirectory;
	private final com.socialcoisa.rede.jobs.application.ExternalJobSubmissionService externalJobSubmission;
	private final com.socialcoisa.rede.jobs.application.ExternalJobApplicationService externalJobApplication;
	private final boolean externalListingEnabled;
	private final int externalListingLimit;
	private final com.socialcoisa.rede.companies.application.CompanyService companyService;
	private final com.socialcoisa.rede.jobs.application.JobCompatibilityService compatibility;

	/**
	 * A listagem mostra no máximo duas linhas da descrição (o card do front usa line-clamp-2). O
	 * corpo inteiro continua no detalhe {@code GET /jobs/{id}}; mandar 20 descrições completas na
	 * lista fazia a resposta passar de meio megabyte.
	 */
	static final int LIMITE_DESCRICAO_LISTA = 280;

	JobController(IdempotencyApplicationService idempotency, CurrentUserResolver currentUserResolver,
			JobService jobService, CursorCodec cursorCodec,
			com.socialcoisa.rede.profile.application.port.out.UserProfileRepository userProfileRepository,
			com.socialcoisa.rede.profile.application.ReputationService reputationService,
			ExternalJobRepository externalJobRepository,
			@org.springframework.beans.factory.annotation.Value("${rede.jobs.import.external-listing-enabled:false}") boolean externalListingEnabled,
			@org.springframework.beans.factory.annotation.Value("${rede.jobs.import.external-listing-limit:20}") int externalListingLimit,
			com.socialcoisa.rede.jobs.application.port.out.CompanyDirectoryReader companyDirectory,
			com.socialcoisa.rede.jobs.application.ExternalJobSubmissionService externalJobSubmission,
			com.socialcoisa.rede.jobs.application.ExternalJobApplicationService externalJobApplication,
			com.socialcoisa.rede.companies.application.CompanyService companyService,
			com.socialcoisa.rede.jobs.application.JobCompatibilityService compatibility) {
		this.companyService = companyService;
		this.compatibility = compatibility;
		this.idempotency = idempotency;
		this.currentUserResolver = currentUserResolver;
		this.jobService = jobService;
		this.cursorCodec = cursorCodec;
		this.userProfileRepository = userProfileRepository;
		this.reputationService = reputationService;
		this.companyDirectory = companyDirectory;
		this.externalJobRepository = externalJobRepository;
		this.externalListingEnabled = externalListingEnabled;
		this.externalListingLimit = externalListingLimit;
		this.externalJobSubmission = externalJobSubmission;
		this.externalJobApplication = externalJobApplication;
	}

	@PostMapping
	ResponseEntity<JobContractViews.JobView> create(@RequestBody CreateJobRequest body,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		Job job = jobService.create(body.title(), body.company(), body.logo(), body.location(), body.type(), body.level(),
			body.salary(), body.currency(), body.salaryMin(), body.salaryMax(), body.salaryPeriod(),
			body.description(), body.skills(), toFieldInputs(body.applicationFields()), user.id().value(),
			body.communityAgreement(), body.companyId(), parseDeadline(body.applicationDeadline()));
		return ResponseEntity.status(HttpStatus.CREATED).body(toView(job, user.id().value(), false, false, 0));
	}

	/** Prazo de candidaturas: ausente/nulo = sem prazo; presente precisa ser ISO-8601 válido. */
	private static java.time.Instant parseDeadline(String raw) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		try {
			return java.time.Instant.parse(raw.trim());
		}
		catch (java.time.format.DateTimeParseException exception) {
			throw new ApiException(422, "INVALID_DEADLINE", "Data/hora de prazo inválida: " + raw);
		}
	}

	@GetMapping
	PageResponse<JobContractViews.JobView> jobs(@RequestParam(required = false) String query,
			@RequestParam(required = false) String type, @RequestParam(required = false) String level,
			@RequestParam(required = false) String location,
			@RequestParam(required = false) List<String> skills,
			@RequestParam(required = false) String source, @RequestParam(required = false) String platform,
			@RequestParam(required = false) String workModel,
			@RequestParam(required = false) String employmentType,
			@RequestParam(required = false) String city, @RequestParam(required = false) String state,
			@RequestParam(required = false) String country,
			@RequestParam(required = false) java.math.BigDecimal salaryMin,
			@RequestParam(required = false) Boolean remoteOnly,
			@RequestParam(required = false) String publishedAfter,
			@RequestParam(required = false) String sort,
			@RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		limit = pageLimit(limit);
		// As ABAS: EXTERNAL devolve SO as externas (com filtro de agregador); INTERNAL nunca
		// mistura. Sem `source` mantem o comportamento antigo (internas + externas na 1a pagina).
		boolean soExternas = "EXTERNAL".equalsIgnoreCase(source);
		boolean soInternas = "INTERNAL".equalsIgnoreCase(source);
		String viewer = viewerId(sessionToken);
		if (soExternas) {
			return externalPage(query, platform, level, workModel, employmentType, city, state, country,
				salaryMin, remoteOnly, publishedAfter, sort, cursor, limit, viewer);
		}
		Instant before = cursorCodec.decode(cursor).orElse(null);
		List<Job> jobs = jobService.list(query, type, level, location, skills, before, limit);
		// Externas nao tem tipo/nivel/local/skills: se o usuario filtrou por isso, elas nao entram.
		boolean structuralFilters = org.springframework.util.StringUtils.hasText(type)
			|| org.springframework.util.StringUtils.hasText(level)
			|| org.springframework.util.StringUtils.hasText(location)
			|| (skills != null && !skills.isEmpty());
		boolean firstPage = cursor == null;
		return page(jobs, limit, viewer, PageKind.LIST,
			!soInternas && firstPage && !structuralFilters, query);
	}

	/** As FAVORITAS: ids salvos resolvidos dos dois lados (interna e externa), na ordem do save. */
	@GetMapping("/saved")
	PageResponse<JobContractViews.JobView> saved(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		String viewer = viewerId(sessionToken);
		if (viewer == null) {
			throw new com.socialcoisa.rede.shared.web.ApiException(401, "UNAUTHENTICATED",
				"Sessao obrigatoria para ver as vagas favoritas.");
		}
		List<String> ids = jobService.savedJobIds(viewer);
		if (ids.isEmpty()) {
			return new PageResponse<>(List.of(), null);
		}
		java.util.Map<String, Job> internas = new java.util.HashMap<>();
		for (Job job : jobService.findByIds(ids)) {
			internas.put(job.id(), job);
		}
		java.util.Map<String, ExternalJob> externas = new java.util.HashMap<>();
		for (ExternalJob ext : externalJobRepository.findByIds(ids)) {
			externas.put(ext.id(), ext);
		}
		List<JobContractViews.JobView> views = new java.util.ArrayList<>();
		for (String id : ids) {
			Job interna = internas.get(id);
			if (interna != null) {
				JobContractViews.JobView view = toView(interna, viewer, false, true, 0);
				views.add(view);
				continue;
			}
			ExternalJob ext = externas.get(id);
			if (ext != null) {
				JobContractViews.JobView base = toExternalView(ext);
				views.add(new JobContractViews.JobView(base.id(), base.title(), base.company(), base.logo(),
					base.location(), base.type(), base.level(), base.salary(), base.currency(), base.skills(), base.postedAt(),
					base.applicationsCount(), base.applied(), true, false, 0, null, base.applicationFields(),
					base.status(), base.closedAt(), base.sourceType(), base.sourceUrl(), base.sourcePlatform(),
					base.applyEmail(), base.description(), base.salaryMin(), base.salaryMax(),
					base.salaryPeriod(), base.salaryLabel(), base.salaryNotInformed(), null, null,
					base.externalDetails()));
			}
		}
		return new PageResponse<>(views, null);
	}

	/** Os agregadores das externas (o filtro da aba). Cache do adapter ja cobre. */
	@GetMapping("/platforms")
	List<String> platforms() {
		// "Comunidade" é a origem das cadastradas no Énóis: tem filtro próprio e não entra na
		// lista de agregadores.
		return externalJobRepository.distinctPlatforms().stream()
			.filter(name -> !com.socialcoisa.rede.jobs.application.ExternalJobSubmissionService.COMMUNITY_PLATFORM
				.equals(name))
			.toList();
	}

	/**
	 * Cadastra uma vaga EXTERNA (achada em outro site): o enois lista, e o "Candidatar-se" vai para
	 * o link de origem. Mesmo gate de reputacao da vaga da casa, dedupe por URL e idempotencia.
	 */
	@PostMapping("/external")
	ResponseEntity<String> createExternal(@RequestBody CreateExternalJobRequest body,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(Map.of(
			"title", body.title() == null ? "" : body.title(),
			"company", body.company() == null ? "" : body.company(),
			"location", body.location() == null ? "" : body.location(),
			"url", body.url() == null ? "" : body.url()));
		return idempotency.execute(user.id(), "POST", "/api/jobs/external", idempotencyKey, hash, () -> {
			ExternalJob job = externalJobSubmission.submit(user.id().value(), body.title(), body.company(),
				body.location(), body.url(), body.description(), body.salaryMin(), body.salaryMax(),
				body.salaryPeriod(), body.applyEmail(), body.communityAgreement(),
				Boolean.TRUE.equals(body.salaryNotInformed()));
			return new CommandResponse(201, toExternalView(job, true));
		});
	}

	/** As vagas externas que EU cadastrei (a tela lista e permite excluir). */
	@GetMapping("/external/mine")
	List<JobContractViews.JobView> myExternalJobs(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return externalJobSubmission.mine(user.id().value()).stream()
			.map(job -> toExternalView(job, true))
			.toList();
	}

	/**
	 * Prévia do e-mail de candidatura a uma vaga externa: destinatário, assunto, corpo e se há
	 * currículo para anexar. Nada é enviado — é o que a pessoa revisa antes de confirmar.
	 */
	@GetMapping("/external/{externalJobId}/application")
	ExternalApplicationDraftView externalApplicationDraft(@PathVariable String externalJobId,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		var draft = externalJobApplication.draft(externalJobId, user.id().value());
		return new ExternalApplicationDraftView(draft.recipientEmail(), draft.subject(), draft.body(),
			draft.resumeAvailable(), draft.resumeName(), draft.jobTitle(), draft.company(), draft.jobUrl());
	}

	/**
	 * Envia a candidatura pelo Énóis, com o currículo anexado de verdade.
	 *
	 * O corpo exige `confirmed = true`: sem confirmação explícita nada sai. O retorno diz se o
	 * anexo foi junto — quando o download do currículo falha, o e-mail sai sem ele e a resposta
	 * informa `resumeAttached = false` (nunca o contrário).
	 */
	@PostMapping("/external/{externalJobId}/application")
	ResponseEntity<String> applyExternal(@PathVariable String externalJobId,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@RequestBody(required = false) JobContractViews.ExternalApplyRequest body) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(Map.of("externalJobId", externalJobId,
			"confirmed", body != null && Boolean.TRUE.equals(body.confirmed()),
			"message", body == null || body.message() == null ? "" : body.message()));
		return idempotency.execute(user.id(), "POST", "/api/jobs/external/{externalJobId}/application",
			idempotencyKey, hash, () -> {
				var application = externalJobApplication.apply(externalJobId, user.id().value(),
					body != null && Boolean.TRUE.equals(body.confirmed()),
					body == null ? null : body.message());
				return new CommandResponse(201, new JobContractViews.ExternalApplicationView(application.id(),
					application.externalJobId(), application.recipientEmail(), application.subject(),
					application.resumeAttached(), application.resumeName(), application.status(),
					application.appliedAt().toString()));
			});
	}

	/** Histórico das candidaturas externas enviadas pelo Énóis. */
	@GetMapping("/external/applications/mine")
	List<JobContractViews.ExternalApplicationView> myExternalApplications(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam(defaultValue = "50") int limit) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return externalJobApplication.mine(user.id().value(), limit).stream()
			.map(application -> new JobContractViews.ExternalApplicationView(application.id(), application.externalJobId(),
				application.recipientEmail(), application.subject(), application.resumeAttached(),
				application.resumeName(), application.status(), application.appliedAt().toString()))
			.toList();
	}

	/** Exclui uma vaga externa CADASTRADA POR MIM (as importadas nao tem dono). */
	@DeleteMapping("/external/{externalJobId}")
	ResponseEntity<Void> deleteExternal(@PathVariable String externalJobId,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		externalJobSubmission.remove(user.id().value(), externalJobId);
		return ResponseEntity.noContent().build();
	}

	/** Vagas publicadas pelo usuario autenticado (com o total de candidaturas recebidas). */
	@GetMapping("/mine")
	PageResponse<JobContractViews.JobView> mine(@RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "20") int limit,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		limit = pageLimit(limit);
		Instant before = cursorCodec.decode(cursor).orElse(null);
		List<Job> jobs = jobService.listMine(user.id().value(), before, limit);
		return page(jobs, limit, user.id().value(), PageKind.MINE, false, null);
	}

	@GetMapping("/companies")
	List<Map<String, Object>> companies(@RequestParam(required = false) String query,
			@RequestParam(defaultValue = "60") int limit) {
		// A `origem` separa as duas abas da tela de empresas (Énóis × plataformas externas):
		// sem ela no corpo, a aba "Plataformas externas" ficava sempre vazia, porque o front
		// filtra por `c.origem === "externa"` — e um campo ausente nunca é "externa".
		return companyDirectory.directory(query, Math.min(Math.max(limit, 1), 200)).stream()
			.map(c -> Map.<String, Object>of(
				"name", c.name(),
				"logo", c.logo() == null ? "" : c.logo(),
				"openJobs", c.openJobs(),
				"origem", c.origem() == null ? CompanyDirectoryReader.ORIGEM_ENOIS : c.origem()))
			.toList();
	}

	@GetMapping("/{jobId}")
	JobContractViews.JobView job(@PathVariable String jobId,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		String viewer = viewerId(sessionToken);
		// A listagem publica inclui vagas externas persistidas em tabela separada.
		// Seus identificadores pertencem ao namespace ext_; elas nao aceitam candidatura interna.
		if (externalListingEnabled && jobId.startsWith("ext_")) {
			var external = externalJobRepository.findById(jobId);
			if (external.isPresent()) return toExternalView(external.get(), false, viewer != null);
		}
		Job job = jobService.getById(jobId);
		boolean owner = viewer != null && viewer.equals(job.postedBy());
		// O dono NUNCA e candidato na propria vaga (o apply bloqueia isso). Se houver uma
		// candidatura orfa (criada antes da regra), ela nao pode marcar o dono como "Inscrito".
		boolean applied = !owner && viewer != null
			&& jobService.appliedJobIds(viewer, List.of(job.id())).contains(job.id());
		boolean saved = viewer != null && jobService.savedJobIds(viewer, List.of(job.id())).contains(job.id());
		return toView(job, viewer, applied, saved, owner ? jobService.applicationsCount(job.id()) : 0);
	}

	@PutMapping("/{jobId}")
	ResponseEntity<JobContractViews.JobView> update(@PathVariable String jobId, @RequestBody CreateJobRequest body,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		Job job = jobService.update(jobId, body.title(), body.company(), body.logo(), body.location(), body.type(),
			body.level(), body.salary(), body.currency(), body.salaryMin(), body.salaryMax(), body.salaryPeriod(),
			body.description(), body.skills(), toFieldInputs(body.applicationFields()), user.id().value());
		return ResponseEntity.ok(toView(job, user.id().value(), false, false, jobService.applicationsCount(job.id())));
	}

	/**
	 * Encerra a vaga. Usa `resolve` (que lanca) e nao o `viewerId` tolerante: autorizacao nao pode
	 * ser "nao resolvi a sessao, entao trato como se nao fosse o dono".
	 */
	@PostMapping("/{jobId}/close")
	ResponseEntity<JobContractViews.JobView> close(@PathVariable String jobId,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		Job job = jobService.close(jobId, user.id().value());
		return ResponseEntity.ok(
			toView(job, user.id().value(), false, false, jobService.applicationsCount(job.id())));
	}

	/**
	 * Reabre a vaga encerrada: volta a aceitar candidaturas preservando tudo o que chegou.
	 * Autor comanda sempre; na vaga de página, CONFIGURE_PROCESS também.
	 */
	@PostMapping("/{jobId}/reopen")
	ResponseEntity<JobContractViews.JobView> reopen(@PathVariable String jobId,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		Job job = jobService.reopen(jobId, user.id().value());
		return ResponseEntity.ok(
			toView(job, user.id().value(), false, false, jobService.applicationsCount(job.id())));
	}

	/** Define (ou remove, com corpo nulo/vazio) o prazo de candidaturas. */
	@PutMapping("/{jobId}/deadline")
	ResponseEntity<JobContractViews.JobView> setDeadline(@PathVariable String jobId,
			@RequestBody(required = false) DeadlineRequest body,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		Job job = jobService.setDeadline(jobId, user.id().value(), parseDeadline(body == null ? null : body.deadline()));
		return ResponseEntity.ok(toView(job, user.id().value(), false, false,
			jobService.applicationsCount(job.id())));
	}

	record DeadlineRequest(String deadline) {
	}

	@DeleteMapping("/{jobId}")
	ResponseEntity<DeleteResultView> delete(@PathVariable String jobId,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		JobService.DeleteResult result = jobService.delete(jobId, user.id().value());
		// O aviso volta na resposta: quem excluiu com candidatos sem resposta precisa saber
		// na hora que a credibilidade é afetada (item 7 do backlog).
		return ResponseEntity.ok(new DeleteResultView(result.jobId(), result.unanswered(), result.penalized()));
	}

	record DeleteResultView(String jobId, int unanswered, boolean penalized) {
	}

	private enum PageKind {
		LIST, MINE
	}

	/** Teto das listagens de vagas (inclusive a aba de externas). */
	private static int pageLimit(int limit) {
		return Math.clamp(limit, 1, 100);
	}

	private static Long parseCursorId(String tieBreak) {
		try {
			return tieBreak == null ? null : Long.valueOf(tieBreak);
		}
		catch (NumberFormatException invalid) {
			throw new ApiException(400, "INVALID_CURSOR", "Cursor inválido.");
		}
	}

	private PageResponse<JobContractViews.JobView> page(List<Job> jobs, int limit, String viewer, PageKind kind,
			boolean includeExternal, String externalQuery) {
		String nextCursor = jobs.size() == limit
			? cursorCodec.encode(jobs.get(jobs.size() - 1).postedAt()) : null;
		return page(jobs, viewer, kind, includeExternal, externalQuery, nextCursor);
	}

	private PageResponse<JobContractViews.JobView> page(List<Job> jobs, String viewer, PageKind kind,
			boolean includeExternal, String externalQuery, String nextCursor) {
		List<String> ids = jobs.stream().map(Job::id).toList();
		boolean authenticated = viewer != null;
		Set<String> appliedIds = switch (kind) {
			case MINE -> Set.of();
			case LIST -> authenticated ? jobService.appliedJobIds(viewer, ids) : Set.of();
		};
		Set<String> savedIds = authenticated ? jobService.savedJobIds(viewer, ids) : Set.of();
		Map<String, Integer> counts = authenticated ? jobService.applicationsCountByJobIds(ids) : Map.of();
		Map<String, String> slugs = companySlugs(jobs);
		// O perfil é lido UMA vez para a página inteira: o score é o mesmo cálculo em cada linha.
		var compat = compatibility.forViewer(viewer);
		List<JobContractViews.JobView> items = jobs.stream()
			.map(job -> {
				boolean owner = authenticated && viewer.equals(job.postedBy());
				int matchScore = owner ? 0
					: compat.scoreOf(job.skills(),
						job.title() + " " + (job.description() == null ? "" : job.description()),
						job.location(), null, null);
				return new JobContractViews.JobView(job.id(), job.title(), job.company(), job.logo(), job.location(), job.type(),
					job.level(), job.salary(), job.currency(), job.skills(),
					job.postedAt() != null ? job.postedAt().toString() : null, matchScore,
					!owner && appliedIds.contains(job.id()), savedIds.contains(job.id()), owner,
					owner ? counts.getOrDefault(job.id(), 0) : 0, authorOf(job), fieldViews(job),
					job.status().name(), job.closedAt() != null ? job.closedAt().toString() : null,
					"INTERNAL", null, null, null,
					kind == PageKind.LIST ? resumoLista(job.description()) : job.description(),
					formatAmount(job.salaryMin()), formatAmount(job.salaryMax()),
					job.salaryPeriod(), salaryLabel(job), false, slugs.get(job.companyId()),
					job.applicationDeadline() != null ? job.applicationDeadline().toString() : null, null);
			})
			.toList();
		// Vagas externas entram DEPOIS das internas, so na 1a pagina da busca publica, e respeitando
		// a pesquisa por titulo (elas nao tem tipo/nivel/local para filtrar).
		if (!includeExternal || !externalListingEnabled) {
			return new PageResponse<>(items, nextCursor);
		}
		List<JobContractViews.JobView> merged = new java.util.ArrayList<>(items);
		merged.addAll(externalJobViews(externalQuery, viewer));
		return new PageResponse<>(merged, nextCursor);
	}

	/**
	 * Aba de vagas externas: busca com filtros combinados, ordenação e cursor.
	 *
	 * A listagem geral (sem `source`) continua usando {@link #externalJobViews} — ela é um
	 * complemento da primeira página das internas, não uma busca própria.
	 */
	private PageResponse<JobContractViews.JobView> externalPage(String query, String platform, String level, String workModel,
			String employmentType, String city, String state, String country, java.math.BigDecimal salaryMin,
			Boolean remoteOnly, String publishedAfter, String sort, String cursor, int limit,
			String viewer) {
		Instant before = cursorCodec.decode(cursor).orElse(null);
		Instant after = null;
		if (org.springframework.util.StringUtils.hasText(publishedAfter)) {
			try {
				after = Instant.parse(publishedAfter.trim());
			}
			catch (RuntimeException exception) {
				throw new ApiException(400, "INVALID_DATE", "Data de publicação inválida.");
			}
		}
		String normalizedSort = normalizeSort(sort);
		String requestedPlatform = blankToNull(platform);
		// A aba de externas não mistura as vagas cadastradas pela comunidade (têm aba própria) —
		// MAS, quando a própria comunidade é a plataforma pedida, excluí-la daria lista vazia.
		String excludedPlatform = requestedPlatform == null
			? com.socialcoisa.rede.jobs.application.ExternalJobSubmissionService.COMMUNITY_PLATFORM
			: null;
		var search = new com.socialcoisa.rede.jobs.application.port.out.ExternalJobSearch(
			org.springframework.util.StringUtils.hasText(query) ? query.trim() : null,
			requestedPlatform, excludedPlatform,
			normalizeLevel(level), normalizeWorkModel(workModel),
			org.springframework.util.StringUtils.hasText(employmentType) ? employmentType.trim().toUpperCase() : null,
			blankToNull(city), blankToNull(state), blankToNull(country), salaryMin, remoteOnly, after,
			normalizedSort, before, limit);
		List<ExternalJob> found = externalJobRepository.search(search);
		boolean showApplyEmail = viewer != null;
		var compat = compatibility.forViewer(viewer);
		List<JobContractViews.JobView> items = found.stream()
			.map(job -> toExternalView(job, false, showApplyEmail, compat, true)).toList();
		// Cursor só na ordenação por data: nas outras, a posição não é estável entre páginas.
		String nextCursor = null;
		if (found.size() == limit
				&& com.socialcoisa.rede.jobs.application.port.out.ExternalJobSearch.SORT_RECENT
					.equals(normalizedSort)) {
			var last = found.getLast();
			nextCursor = last.details() == null ? null : cursorCodec.encode(last.details().publishedAt());
		}
		return new PageResponse<>(items, nextCursor);
	}

	private static String blankToNull(String value) {
		return org.springframework.util.StringUtils.hasText(value) ? value.trim() : null;
	}

	/** Ordenação desconhecida cai no padrão em vez de dar 400: é preferência, não filtro. */
	private static String normalizeSort(String sort) {
		if (!org.springframework.util.StringUtils.hasText(sort)) {
			return com.socialcoisa.rede.jobs.application.port.out.ExternalJobSearch.SORT_RECENT;
		}
		String value = sort.trim().toLowerCase(java.util.Locale.ROOT);
		return switch (value) {
			case com.socialcoisa.rede.jobs.application.port.out.ExternalJobSearch.SORT_SALARY,
				com.socialcoisa.rede.jobs.application.port.out.ExternalJobSearch.SORT_RELEVANCE -> value;
			default -> com.socialcoisa.rede.jobs.application.port.out.ExternalJobSearch.SORT_RECENT;
		};
	}

	/** Nível fora do conjunto aceito é ignorado (não é erro do usuário, é filtro sem efeito). */
	private static String normalizeLevel(String level) {
		if (!org.springframework.util.StringUtils.hasText(level)) {
			return null;
		}
		String value = level.trim().toUpperCase(java.util.Locale.ROOT);
		return com.socialcoisa.rede.jobs.application.port.out.ExternalJobSearch.LEVELS.contains(value) ? value : null;
	}

	private static String normalizeWorkModel(String workModel) {
		if (!org.springframework.util.StringUtils.hasText(workModel)) {
			return null;
		}
		String value = workModel.trim().toUpperCase(java.util.Locale.ROOT);
		return com.socialcoisa.rede.jobs.application.port.out.ExternalJobSearch.WORK_MODELS.contains(value)
			? value : null;
	}

	/**
	 * Vagas externas JA SALVAS no banco (tabela propria, atualizadas pelo worker da meia-noite) —
	 * nao buscamos a fonte a cada requisicao. Entram DEPOIS das internas.
	 */
	private List<JobContractViews.JobView> externalJobViews(String query, String viewer) {
		// A listagem de "externas" (agregadores) NAO mistura as criadas pela comunidade: elas têm
		// filtro próprio ("Vaga externa criada no Énóis" = plataforma Comunidade). A busca já
		// filtra as removidas/expiradas — o complemento da primeira página não pode mostrá-las.
		var search = com.socialcoisa.rede.jobs.application.port.out.ExternalJobSearch.recent(
			org.springframework.util.StringUtils.hasText(query) ? query.trim() : null, null,
			com.socialcoisa.rede.jobs.application.ExternalJobSubmissionService.COMMUNITY_PLATFORM,
			externalListingLimit);
		var compat = compatibility.forViewer(viewer);
		boolean showApplyEmail = viewer != null;
		return externalJobRepository.search(search).stream()
			.map(job -> toExternalView(job, false, showApplyEmail, compat, true)).toList();
	}

	private JobContractViews.JobView toExternalView(ExternalJob job) {
		return toExternalView(job, false, true);
	}

	/** `owner`: a vaga externa foi cadastrada por quem esta vendo (a tela mostra "excluir"). */
	private JobContractViews.JobView toExternalView(ExternalJob job, boolean owner) {
		return toExternalView(job, owner, true);
	}

	/**
	 * `showApplyEmail`: o e-mail de candidatura so vai para quem esta autenticado. A listagem
	 * publica de vagas externas expunha o endereco para qualquer visitante.
	 */
	private JobContractViews.JobView toExternalView(ExternalJob job, boolean owner, boolean showApplyEmail) {
		return toExternalView(job, owner, showApplyEmail, null);
	}

	/**
	 * `compat` nulo = visitante (sem perfil): o score fica 0 e a tela não mostra o selo. A vaga
	 * externa raramente lista requisitos, então o sinal de tecnologia vem do texto do anúncio.
	 */
	private JobContractViews.JobView toExternalView(ExternalJob job, boolean owner, boolean showApplyEmail,
			com.socialcoisa.rede.jobs.domain.JobCompatibility compat) {
		return toExternalView(job, owner, showApplyEmail, compat, false);
	}

	private JobContractViews.JobView toExternalView(ExternalJob job, boolean owner, boolean showApplyEmail,
			com.socialcoisa.rede.jobs.domain.JobCompatibility compat, boolean resumirDescricao) {
		var details = job.details();
		int matchScore = compat == null ? 0
			: compat.scoreOf(List.of(), job.title() + " " + (job.description() == null ? "" : job.description()),
				details == null ? null : details.city(), details == null ? null : details.state(),
				details == null ? null : details.workModel());
		String descricao = resumirDescricao ? resumoLista(job.description()) : job.description();
		return new JobContractViews.JobView(job.id(), job.title(), job.company(), null, job.location(), null, null,
			job.salary(), job.currency(), List.of(),
			job.importedAt() != null ? job.importedAt().toString() : null, matchScore, false, false, owner, 0, null,
			List.of(), "OPEN", null, "EXTERNAL", job.url(), job.platform(),
			showApplyEmail ? job.applyEmail() : null,
			descricao, job.salaryMin(), job.salaryMax(), job.salaryPeriod(), externalSalaryLabel(job),
			job.salaryNotInformed(), null, null, JobContractViews.ExternalDetailsView.of(job));
	}

	/** Resumo da descrição para o card da listagem: preserva o início até o limite, sem quebrar par. */
	static String resumoLista(String descricao) {
		if (descricao == null || descricao.isEmpty()) {
			return descricao;
		}
		if (descricao.codePointCount(0, descricao.length()) <= LIMITE_DESCRICAO_LISTA) {
			return descricao;
		}
		int fim = descricao.offsetByCodePoints(0, LIMITE_DESCRICAO_LISTA);
		return descricao.substring(0, fim).stripTrailing() + "…";
	}

	private JobContractViews.JobView toView(Job job, String viewer, boolean applied, boolean saved, int applicationsCount) {
		return toView(job, viewer, applied, saved, applicationsCount, compatibility.forViewer(viewer));
	}

	/**
	 * `compat` já resolvido: a listagem lê o perfil uma vez e reaproveita em todas as linhas.
	 * O dono da vaga não recebe score — ele não é candidato na própria vaga.
	 */
	private JobContractViews.JobView toView(Job job, String viewer, boolean applied, boolean saved, int applicationsCount,
			com.socialcoisa.rede.jobs.domain.JobCompatibility compat) {
		boolean owner = viewer != null && viewer.equals(job.postedBy());
		int matchScore = owner || compat == null ? 0
			: compat.scoreOf(job.skills(), job.title() + " " + (job.description() == null ? "" : job.description()),
				job.location(), null, null);
		return new JobContractViews.JobView(job.id(), job.title(), job.company(), job.logo(), job.location(), job.type(), job.level(),
			job.salary(), job.currency(), job.skills(), job.postedAt() != null ? job.postedAt().toString() : null,
			matchScore, applied, saved, owner, applicationsCount, authorOf(job),
			fieldViews(job), job.status().name(), job.closedAt() != null ? job.closedAt().toString() : null,
			"INTERNAL", null, null, null,
			job.description(), formatAmount(job.salaryMin()), formatAmount(job.salaryMax()),
			job.salaryPeriod(), salaryLabel(job), false, companySlugs(List.of(job)).get(job.companyId()),
			job.applicationDeadline() != null ? job.applicationDeadline().toString() : null, null);
	}

	/** Slug of the company page each job is linked to, in one read (jobs without a page are left out). */
	Map<String, String> companySlugs(List<Job> jobs) {
		Set<String> ids = jobs.stream().map(Job::companyId).filter(java.util.Objects::nonNull)
			.collect(java.util.stream.Collectors.toSet());
		Map<String, String> slugs = new java.util.HashMap<>();
		if (!ids.isEmpty()) {
			companyService.byIds(ids).forEach(company -> slugs.put(company.id(), company.slug()));
		}
		return slugs;
	}

	/** Faixa da vaga nova em pt-BR: "R$ 1.500 / mês" ou "de R$ 1.500 até R$ 2.000 / mês"; também
	 * usada pelo lado do candidato (a lista de vagas em que a pessoa se candidatou). */
	static String salaryLabel(Job job) {
		if (job.salaryMin() == null) {
			return null;
		}
		String symbol = currencySymbol(job.currency());
		String min = symbol + " " + formatAmount(job.salaryMin());
		if (job.salaryMax() != null) {
			return "de " + min + " até " + symbol + " " + formatAmount(job.salaryMax()) + " / "
				+ periodLabel(job.salaryPeriod());
		}
		return min + " / " + periodLabel(job.salaryPeriod());
	}

	/** Faixa da vaga externa cadastrada à mão ("de R$ 1.500 até R$ 2.000 / mês"). */
	private static String externalSalaryLabel(ExternalJob job) {
		if (job.salaryNotInformed()) {
			return "Salário não informado";
		}
		if (!org.springframework.util.StringUtils.hasText(job.salaryMin())) {
			return null;
		}
		String symbol = currencySymbol(job.currency());
		String min = symbol + " " + amountText(job.salaryMin());
		if (org.springframework.util.StringUtils.hasText(job.salaryMax())) {
			return "de " + min + " até " + symbol + " " + amountText(job.salaryMax()) + " / "
				+ periodLabel(job.salaryPeriod());
		}
		return min + " / " + periodLabel(job.salaryPeriod());
	}

	private static String amountText(String value) {
		try {
			return formatAmount(new java.math.BigDecimal(value.trim().replace(",", ".")));
		}
		catch (RuntimeException invalid) {
			return value.trim();
		}
	}

	private static String currencySymbol(String currency) {
		return switch (currency == null ? "BRL" : currency.toUpperCase(java.util.Locale.ROOT)) {
			case "USD" -> "US$";
			case "EUR" -> "€";
			default -> "R$";
		};
	}

	/** Inteiro sem centavos ("1.500"); com centavos, sempre dois dígitos ("2.500,50"). */
	static String formatAmount(java.math.BigDecimal value) {
		if (value == null) {
			return null;
		}
		java.text.NumberFormat nf = java.text.NumberFormat
			.getNumberInstance(new java.util.Locale("pt", "BR"));
		if (value.stripTrailingZeros().scale() <= 0) {
			nf.setMaximumFractionDigits(0);
		} else {
			nf.setMinimumFractionDigits(2);
			nf.setMaximumFractionDigits(2);
		}
		return nf.format(value);
	}

	private static String periodLabel(String period) {
		return switch (period == null ? "MONTH" : period) {
			case "HOUR" -> "hora";
			case "DAY" -> "dia";
			case "YEAR" -> "ano";
			default -> "mês";
		};
	}

	/** Quem criou a vaga (com reputacao e verificacao): o candidato precisa saber com quem fala. */
	JobContractViews.AuthorView authorOf(Job job) {
		var profile = userProfileRepository.findById(job.postedBy()).orElse(null);
		if (profile == null) {
			return null;
		}
		return new JobContractViews.AuthorView(profile.id(), profile.username(), profile.name(), profile.avatar(), profile.headline(),
			reputationService.reputationOf(profile.id()), profile.identityVerified(), NameStyleView.from(profile));
	}

	List<JobContractViews.ApplicationFieldView> fieldViews(Job job) {
		return job.applicationFields().stream()
			.map(field -> new JobContractViews.ApplicationFieldView(field.id(), field.label(), field.type().name(), field.required(),
				field.visibleIfFieldId(), field.visibleIfValue()))
			.toList();
	}

	/** Resolve o usuario quando ha sessao; listas publicas seguem funcionando sem login. */
	private String viewerId(String sessionToken) {
		try {
			return currentUserResolver.resolve(sessionToken).id().value();
		}
		catch (RuntimeException exception) {
			return null;
		}
	}

	record CreateJobRequest(String title, String company, String logo, String location, String type, String level,
			String salary, String currency, String salaryMin, String salaryMax, String salaryPeriod,
			String description, List<String> skills, boolean communityAgreement,
			List<ApplicationFieldRequest> applicationFields,
			// Optional on create: post for this company page (RECRUITER or above). Ignored on edit.
			String companyId,
			// Prazo para candidaturas, ISO-8601 (nulo = sem prazo). Mudar depois é
			// PUT /{jobId}/deadline, não recriar a vaga.
			String applicationDeadline) {
	}

	/** Cadastro de vaga EXTERNA: so o que a listagem mostra e o link para onde a candidatura vai. */
	record CreateExternalJobRequest(String title, String company, String location, String url,
			String description, String salaryMin, String salaryMax, String salaryPeriod, String applyEmail,
			boolean communityAgreement, Boolean salaryNotInformed) {
	}

	/** `visibleIfFieldId`/`visibleIfValue` tornam o campo condicional (aparece quando a origem casa). */
	record ApplicationFieldRequest(String label, String type, boolean required, String visibleIfFieldId,
			String visibleIfValue) {

		ApplicationFieldRequest(String label, String type, boolean required) {
			this(label, type, required, null, null);
		}
	}

	private List<JobService.JobFieldInput> toFieldInputs(List<ApplicationFieldRequest> fields) {
		if (fields == null) {
			return List.of();
		}
		return fields.stream()
			.map(field -> new JobService.JobFieldInput(field.label(), field.type(), field.required(),
				field.visibleIfFieldId(), field.visibleIfValue()))
			.toList();
	}

	/** O e-mail de candidatura pronto para revisão (nada foi enviado ainda). */
	record ExternalApplicationDraftView(String recipientEmail, String subject, String body,
			boolean resumeAvailable, String resumeName, String jobTitle, String company, String jobUrl) {
	}

}
