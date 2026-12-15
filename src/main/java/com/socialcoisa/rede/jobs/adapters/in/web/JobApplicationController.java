package com.socialcoisa.rede.jobs.adapters.in.web;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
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
import com.socialcoisa.rede.jobs.application.JobInterviewService;
import com.socialcoisa.rede.jobs.application.JobService;
import com.socialcoisa.rede.jobs.domain.Job;
import com.socialcoisa.rede.jobs.domain.JobInterview;
import com.socialcoisa.rede.jobs.domain.JobApplicationStatus;
import com.socialcoisa.rede.jobs.domain.JobApplication;
import com.socialcoisa.rede.jobs.domain.JobApplicationDraft;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;
import com.socialcoisa.rede.shared.web.CursorCodec;
import com.socialcoisa.rede.shared.web.PageResponse;
import com.socialcoisa.rede.shared.web.StatusResponse;

/**
 * A candidatura por todos os lados: o envio do candidato e o autosave do rascunho, a triagem de
 * quem publicou a vaga (estado, entrevista e jornada) e a lista do próprio candidato.
 *
 * <p>Mesma superfície de {@link JobContractController} (`/jobs/{jobId}/applications/...`), arquivo
 * próprio por recurso: a vaga é de {@link JobPostingController}, e o processo seletivo interno
 * (etapas, kanban e ficha) é de {@link SelectionProcessController}. Os tipos de resposta ficam em
 * {@link JobContractViews}: o JSON sai deles, e a forma é o contrato.</p>
 */
@RestController
@RequestMapping("/jobs")
public class JobApplicationController {

	private final IdempotencyApplicationService idempotency;
	private final CurrentUserResolver currentUserResolver;
	private final JobService jobService;
	private final CursorCodec cursorCodec;
	private final JobInterviewService interviewService;
	private final com.socialcoisa.rede.jobs.application.InterviewSlotService interviewSlots;
	private final com.socialcoisa.rede.jobs.application.SelectionProcessService process;
	private final tools.jackson.databind.ObjectMapper objectMapper;
	/** A forma da linha da vaga (autor, campos, slug e o score): a lista do candidato a reusa. */
	private final JobController vaga;
	private final com.socialcoisa.rede.jobs.application.JobCompatibilityService compatibility;

	/** As mesmas dependências do contrato; cada recurso recebe só as que usa. */
	public JobApplicationController(IdempotencyApplicationService idempotency, CurrentUserResolver currentUserResolver,
			JobService jobService, CursorCodec cursorCodec, JobInterviewService interviewService,
			com.socialcoisa.rede.jobs.application.InterviewSlotService interviewSlots,
			com.socialcoisa.rede.jobs.application.SelectionProcessService process,
			tools.jackson.databind.ObjectMapper objectMapper,
			com.socialcoisa.rede.jobs.application.JobCompatibilityService compatibility,
			JobController vaga) {
		this.idempotency = idempotency;
		this.currentUserResolver = currentUserResolver;
		this.jobService = jobService;
		this.cursorCodec = cursorCodec;
		this.interviewService = interviewService;
		this.interviewSlots = interviewSlots;
		this.process = process;
		this.objectMapper = objectMapper;
		this.vaga = vaga;
		this.compatibility = compatibility;
	}

	/** Candidaturas recebidas (somente quem publicou a vaga). */
	@GetMapping("/{jobId}/applications")
	List<JobContractViews.ApplicationView> applications(@PathVariable String jobId,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam(defaultValue = "50") int limit) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		java.util.Map<String, JobInterview> interviews = interviewService.scheduledByApplication(jobId, user.id().value());
		return jobService.applicationsOf(jobId, user.id().value(), limit).stream()
			.map(application -> new JobContractViews.ApplicationView(application.id(), application.jobId(),
				application.status().name(),
				application.appliedAt().toString(), application.answers().size(),
				toCandidateView(application), application.message(),
				application.answers().stream()
					.map(answer -> new JobContractViews.AnswerView(answer.label(), answer.value()))
					.toList(),
				application.feedback(),
				application.reviewedAt() != null ? application.reviewedAt().toString() : null,
				interviews.containsKey(application.id()) ? JobContractViews.InterviewView.of(interviews.get(application.id())) : null))
			.toList();
	}

	/**
	 * Triagem: o dono da vaga move a candidatura de estado.
	 *
	 * Usa `resolve` (que lanca) como o encerramento — autorizacao nao pode ser "nao resolvi a sessao,
	 * entao trato como se nao fosse o dono". O estado e validado no dominio, e o candidato e avisado
	 * depois de a mudanca estar persistida.
	 */
	/**
	 * "Minhas candidaturas": o que a pessoa se candidatou, com o estado e o retorno do empregador.
	 *
	 * Antes a tela listava as VAGAS (sem o estado da candidatura), entao o "nao selecionado" com o
	 * motivo so existia no aviso — quem quisesse reler tinha de garimpar a conversa.
	 */
	@GetMapping("/applications/mine")
	List<JobContractViews.MyApplicationView> myApplications(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam(defaultValue = "50") int limit) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		var applications = jobService.myApplications(user.id().value(), Math.min(limit, 100));
		java.util.Map<String, JobInterview> interviews = interviewService.scheduledForCandidate(applications);
		// O nome da etapa vem da mesma fonte do board (último movimento): o candidato vê "Entrevista
		// técnica", não só "IN_REVIEW" — a lista deixa de ser um enum que não diz onde ele está.
		java.util.Map<String, String> stageNames = process.currentStageNames(applications);
		return applications.stream()
			.map(application -> {
				Job job = jobService.getById(application.jobId());
				JobInterview interview = interviews.get(application.id());
				return new JobContractViews.MyApplicationView(application.id(), application.jobId(), job.title(), job.company(),
					application.status().name(), stageNames.get(application.id()), application.feedback(),
					application.reviewedAt() != null ? application.reviewedAt().toString() : null,
					application.appliedAt().toString(),
					interview != null ? JobContractViews.InterviewView.of(interview) : null);
			})
			.toList();
	}

	/**
	 * A jornada da candidatura como o CANDIDATO a acompanha: o fluxo da vaga (etapas nomeadas, na
	 * ordem), o histórico em ordem e a etapa atual. Quem vê é quem participa — o próprio candidato
	 * e quem comanda a vaga; terceiro recebe 403. Nota interna e avaliação nunca entram aqui; o
	 * retorno que o candidato tem direito já vem em {@code feedback}.
	 */
	@GetMapping("/{jobId}/applications/{applicationId}/journey")
	JobContractViews.JourneyView journey(@PathVariable String jobId, @PathVariable String applicationId,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return JobContractViews.JourneyView.of(process.journey(jobId, applicationId, user.id().value()));
	}

	@PatchMapping("/{jobId}/applications/{applicationId}")
	ResponseEntity<JobContractViews.ApplicationView> updateApplicationStatus(@PathVariable String jobId,
			@PathVariable String applicationId,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestBody UpdateApplicationStatusRequest body) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		JobApplicationStatus status = parseStatus(body == null ? null : body.status());
		JobApplication updated = jobService.updateApplicationStatus(jobId, applicationId, user.id().value(), status,
			body == null ? null : body.feedback());
		return ResponseEntity.ok(new JobContractViews.ApplicationView(updated.id(), updated.jobId(), updated.status().name(),
			updated.appliedAt().toString(), updated.answers().size(), updated.feedback(),
			updated.reviewedAt() != null ? updated.reviewedAt().toString() : null));
	}

	/**
	 * Marca a entrevista da candidatura (ou reagenda a que já está valendo). Só quem publicou a vaga.
	 * A entrevista vira compromisso na agenda dos dois lados pela porta de origem do calendário.
	 */
	@PostMapping("/{jobId}/applications/{applicationId}/interview")
	ResponseEntity<JobContractViews.InterviewView> scheduleInterview(@PathVariable String jobId,
			@PathVariable String applicationId,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestBody InterviewRequest body) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		JobInterview interview = interviewService.schedule(jobId, applicationId, user.id().value(),
			parseInstant(body == null ? null : body.startsAt(), "startsAt"),
			parseInstant(body == null ? null : body.endsAt(), "endsAt"),
			body == null ? null : body.timeZoneId(), body == null ? null : body.notes());
		return ResponseEntity.status(HttpStatus.CREATED)
			.body(JobContractViews.InterviewView.withConflicts(interview, interviewSlots.conflictsOf(user.id().value(), interview)));
	}

	/** Reagenda uma entrevista existente. A origem não muda, então as duas entradas da agenda movem. */
	@PatchMapping("/{jobId}/applications/{applicationId}/interview/{interviewId}")
	ResponseEntity<JobContractViews.InterviewView> rescheduleInterview(@PathVariable String jobId,
			@PathVariable String applicationId, @PathVariable String interviewId,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestBody InterviewRequest body) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		JobInterview interview = interviewService.reschedule(jobId, applicationId, interviewId, user.id().value(),
			parseInstant(body == null ? null : body.startsAt(), "startsAt"),
			parseInstant(body == null ? null : body.endsAt(), "endsAt"),
			body == null ? null : body.timeZoneId(), body == null ? null : body.notes());
		return ResponseEntity.ok(
			JobContractViews.InterviewView.withConflicts(interview, interviewSlots.conflictsOf(user.id().value(), interview)));
	}

	/** Desmarca a entrevista e cancela os dois compromissos da agenda. */
	@DeleteMapping("/{jobId}/applications/{applicationId}/interview/{interviewId}")
	ResponseEntity<JobContractViews.InterviewView> cancelInterview(@PathVariable String jobId,
			@PathVariable String applicationId, @PathVariable String interviewId,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		JobInterview interview = interviewService.cancel(jobId, applicationId, interviewId, user.id().value());
		return ResponseEntity.ok(JobContractViews.InterviewView.of(interview));
	}

	/** Entrevistas da candidatura: o empregador e o candidato veem; mais ninguém. */
	@GetMapping("/{jobId}/applications/{applicationId}/interview")
	List<JobContractViews.InterviewView> interviews(@PathVariable String jobId, @PathVariable String applicationId,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return interviewService.ofApplication(jobId, applicationId, user.id().value()).stream()
			.map(JobContractViews.InterviewView::of)
			.toList();
	}

	/**
	 * Candidatura. O corpo traz a mensagem opcional e as respostas dos campos que o autor definiu —
	 * os obrigatorios sao validados aqui, e a candidatura e entregue ao empregador por e-mail e DM.
	 */
	@PostMapping("/{jobId}/applications")
	ResponseEntity<String> apply(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String jobId,
			@RequestBody(required = false) ApplyRequest body) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(Map.of("jobId", jobId, "body", body == null ? Map.of() : body));
		return idempotency.execute(user.id(), "POST", "/api/jobs/{jobId}/applications", idempotencyKey, hash,
			() -> {
				var application = jobService.apply(jobId, user.id().value(), body == null ? null : body.message(),
					toAnswerInputs(body == null ? null : body.answers()));
				return new CommandResponse(201, new JobContractViews.ApplicationView(application.id(), jobId, application.status().name(),
					application.appliedAt().toString(), application.answers().size()));
			});
	}

@org.springframework.web.bind.annotation.PutMapping("/{jobId}/applications/draft")
	DraftView saveDraft(@PathVariable String jobId,
			@org.springframework.web.bind.annotation.RequestBody(required = false) DraftRequest body,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		JobApplicationDraft draft = jobService.saveDraft(jobId, user.id().value(),
			body == null || body.answers() == null ? Map.of() : body.answers());
		return new DraftView(draft.updatedAt().toString());
	}

@org.springframework.web.bind.annotation.GetMapping("/{jobId}/applications/draft")
	Object draft(@PathVariable String jobId,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return jobService.draftOf(jobId, user.id().value())
			.map(draft -> (Object) new DraftBodyView(draft.answers(), draft.updatedAt().toString()))
			.orElse(Map.of());
	}

	@PostMapping("/{jobId}/saves")
	ResponseEntity<String> save(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String jobId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(Map.of("jobId", jobId));
		return idempotency.execute(user.id(), "POST", "/api/jobs/{jobId}/saves", idempotencyKey, hash,
			() -> {
				jobService.save(jobId, user.id().value());
				return new CommandResponse(200, new StatusResponse(jobId, "SAVED"));
			});
	}

	@DeleteMapping("/{jobId}/saves")
	ResponseEntity<String> removeSave(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String jobId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(Map.of("jobId", jobId));
		return idempotency.execute(user.id(), "DELETE", "/api/jobs/{jobId}/saves", idempotencyKey, hash,
			() -> {
				jobService.removeSave(jobId, user.id().value());
				return new CommandResponse(200, new StatusResponse(jobId, "UNSAVED"));
			});
	}

	/** Vagas em que o usuario autenticado se candidatou. */
	@GetMapping("/applications")
	PageResponse<JobContractViews.JobView> applications(@RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "20") int limit,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		limit = pageLimit(limit);
		var pageCursor = cursorCodec.decodePage(cursor);
		var applications = jobService.listApplications(user.id().value(),
			pageCursor.map(CursorCodec.PageCursor::instant).orElse(null),
			pageCursor.map(decoded -> parseCursorId(decoded.tieBreak())).orElse(null), limit);
		return page(applications.jobs(), user.id().value(),
			cursorCodec.encodePage(applications.lastAppliedAt(), String.valueOf(applications.lastId())));
	}

	/** A página das vagas em que quem pede se candidatou; a linha é a mesma do contrato. */
	private PageResponse<JobContractViews.JobView> page(List<Job> jobs, String viewer, String nextCursor) {
		List<String> ids = jobs.stream().map(Job::id).toList();
		Set<String> savedIds = jobService.savedJobIds(viewer, ids);
		Map<String, Integer> counts = jobService.applicationsCountByJobIds(ids);
		Map<String, String> slugs = vaga.companySlugs(jobs);
		var compat = compatibility.forViewer(viewer);
		List<JobContractViews.JobView> items = jobs.stream()
			.map(job -> {
				boolean owner = viewer.equals(job.postedBy());
				int matchScore = owner ? 0
					: compat.scoreOf(job.skills(),
						job.title() + " " + (job.description() == null ? "" : job.description()),
						job.location(), null, null);
				return new JobContractViews.JobView(job.id(), job.title(), job.company(), job.logo(), job.location(), job.type(),
					job.level(), job.salary(), job.currency(), job.skills(),
					job.postedAt() != null ? job.postedAt().toString() : null, matchScore, true,
					savedIds.contains(job.id()), owner, owner ? counts.getOrDefault(job.id(), 0) : 0,
					vaga.authorOf(job), vaga.fieldViews(job),
					job.status().name(), job.closedAt() != null ? job.closedAt().toString() : null,
					"INTERNAL", null, null, null,
					job.description(), vaga.formatAmount(job.salaryMin()),
					vaga.formatAmount(job.salaryMax()), job.salaryPeriod(),
					vaga.salaryLabel(job), false, slugs.get(job.companyId()),
					job.applicationDeadline() != null ? job.applicationDeadline().toString() : null, null);
			})
			.toList();
		return new PageResponse<>(items, nextCursor);
	}

	/** Teto das listagens de vagas (inclusive a aba de externas). */
	private static int pageLimit(int limit) {
		return Math.clamp(limit, 1, 100);
	}

	/** As três listagens: dá para ver quais são as candidaturas de quem pede. */
	enum PageKind {
		LIST, MINE, APPLICATIONS
	}


	/** Instante ISO-8601; ausente ou inválido é erro do cliente (422), não erro interno. */
	private static Instant parseInstant(String raw, String field) {
		if (raw == null || raw.isBlank()) {
			throw new ApiException(422, "INVALID_INTERVIEW_WINDOW", "Informe " + field + " da entrevista.");
		}
		try {
			return Instant.parse(raw.trim());
		}
		catch (java.time.format.DateTimeParseException exception) {
			throw new ApiException(422, "INVALID_INTERVIEW_WINDOW", "Data/hora inválida em " + field + ": " + raw);
		}
	}

	/** Estado desconhecido e erro do cliente (422), nao erro interno. */
	private JobApplicationStatus parseStatus(String raw) {
		if (raw == null || raw.isBlank()) {
			throw new ApiException(422, "INVALID_STATUS", "Informe o novo estado da candidatura.");
		}
		try {
			return JobApplicationStatus.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
		}
		catch (IllegalArgumentException exception) {
			throw new ApiException(422, "INVALID_STATUS", "Estado de candidatura desconhecido: " + raw);
		}
	}

	/** `visibleIfFieldId`/`visibleIfValue` tornam o campo condicional (aparece quando a origem casa). */
	record ApplicationFieldRequest(String label, String type, boolean required, String visibleIfFieldId,
			String visibleIfValue) {

		ApplicationFieldRequest(String label, String type, boolean required) {
			this(label, type, required, null, null);
		}
	}

	record ApplyRequest(String message, List<AnswerRequest> answers) {
	}

	/** Corpo do autosave: as respostas digitadas até agora, por fieldId. */
	record DraftRequest(Map<String, String> answers) {
	}

	record DraftView(String updatedAt) {
	}

	record DraftBodyView(Map<String, String> answers, String updatedAt) {
	}

	/** `feedback` e obrigatorio ao reprovar (o dominio recusa sem ele). */
	record UpdateApplicationStatusRequest(String status, String feedback) {
	}

	record InterviewRequest(String startsAt, String endsAt, String timeZoneId, String notes) {
	}

	/** Um compromisso que já ocupa o horário da entrevista, na agenda de quem marcou. */

	record AnswerRequest(String fieldId, String value) {
	}

	/** Candidatura como o empregador ve: o retrato do candidato + as respostas. */

	private List<JobService.JobFieldInput> toFieldInputs(List<ApplicationFieldRequest> fields) {
		if (fields == null) {
			return List.of();
		}
		return fields.stream()
			.map(field -> new JobService.JobFieldInput(field.label(), field.type(), field.required(),
				field.visibleIfFieldId(), field.visibleIfValue()))
			.toList();
	}

	private List<JobService.JobAnswerInput> toAnswerInputs(List<AnswerRequest> answers) {
		if (answers == null) {
			return List.of();
		}
		return answers.stream()
			.map(answer -> new JobService.JobAnswerInput(answer.fieldId(), answer.value()))
			.toList();
	}

	/** Le o retrato do candidato congelado na candidatura (JSON gravado no envio). */
	private JobContractViews.CandidateView toCandidateView(com.socialcoisa.rede.jobs.domain.JobApplication application) {
		try {
			var snapshot = objectMapper.readTree(application.candidateSnapshot() == null ? "{}" : application.candidateSnapshot());
			return new JobContractViews.CandidateView(
				application.userId(),
				snapshot.path("name").asText(""),
				snapshot.path("socialName").asText(""),
				snapshot.path("username").asText(""),
				snapshot.path("headline").asText(""),
				snapshot.path("location").asText(""),
				snapshot.path("avatar").asText(""),
				java.util.stream.StreamSupport.stream(snapshot.path("skills").spliterator(), false)
					.map(node -> node.asText("")).filter(text -> !text.isBlank()).toList(),
				snapshot.path("experienceYears").asInt(0),
				snapshot.path("experiencesCount").asInt(0),
				snapshot.path("reputation").asInt(0),
				snapshot.path("identityVerified").asBoolean(false),
				snapshot.path("resumeUrl").asText(""),
				snapshot.path("resumeName").asText(""),
				snapshot.path("identity").asText("SOCIAL"),
				snapshot.path("industry").asText(""));
		}
		catch (Exception exception) {
			return new JobContractViews.CandidateView(application.userId(), "", "", "", "", "", "", List.of(), 0, 0, 0, false, "", "",
				"SOCIAL", "");
		}
	}

	private static Long parseCursorId(String tieBreak) {
		try {
			return tieBreak == null ? null : Long.valueOf(tieBreak);
		}
		catch (NumberFormatException invalid) {
			throw new ApiException(400, "INVALID_CURSOR", "Cursor inválido.");
		}
	}
}
