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
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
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
import com.socialcoisa.rede.jobs.domain.JobApplication;
import com.socialcoisa.rede.jobs.domain.JobApplicationDraft;
import com.socialcoisa.rede.jobs.domain.JobApplicationStatus;
import com.socialcoisa.rede.jobs.domain.JobInterview;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;
import com.socialcoisa.rede.shared.web.StatusResponse;

/**
 * O lado das candidaturas: se candidatar, o rascunho do formulário, o feedback do empregador
 * (triagem), a jornada do candidato e a entrevista.
 *
 * <p>Mesma superfície de {@code /jobs/**}; arquivo próprio porque o antigo {@code
 * JobContractController} acumulava a vaga (agora em {@link JobController}) com este lado. As
 * rotas, os corpos e as respostas são os mesmos.</p>
 */
@RestController
@RequestMapping("/jobs")
class JobApplicationController {

	private final IdempotencyApplicationService idempotency;
	private final CurrentUserResolver currentUserResolver;
	private final JobService jobService;
	private final JobInterviewService interviewService;
	private final com.socialcoisa.rede.jobs.application.InterviewSlotService interviewSlots;
	private final com.socialcoisa.rede.jobs.application.SelectionProcessService process;
	private final tools.jackson.databind.ObjectMapper objectMapper;

	JobApplicationController(IdempotencyApplicationService idempotency, CurrentUserResolver currentUserResolver,
			JobService jobService, JobInterviewService interviewService,
			com.socialcoisa.rede.jobs.application.InterviewSlotService interviewSlots,
			com.socialcoisa.rede.jobs.application.SelectionProcessService process,
			tools.jackson.databind.ObjectMapper objectMapper) {
		this.idempotency = idempotency;
		this.currentUserResolver = currentUserResolver;
		this.jobService = jobService;
		this.interviewService = interviewService;
		this.interviewSlots = interviewSlots;
		this.process = process;
		this.objectMapper = objectMapper;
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

	/**
	 * Triagem: o dono da vaga move a candidatura de estado.
	 *
	 * Usa `resolve` (que lanca) como o encerramento — autorizacao nao pode ser "nao resolvi a sessao,
	 * entao trato como se nao fosse o dono". O estado e validado no dominio, e o candidato e avisado
	 * depois de a mudanca estar persistida.
	 */
	@PatchMapping("/{jobId}/applications/{applicationId}")
	ResponseEntity<JobContractViews.ApplicationView> updateApplicationStatus(@PathVariable String jobId,
			@PathVariable String applicationId,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestBody JobContractViews.UpdateApplicationStatusRequest body) {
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
			@RequestBody JobContractViews.InterviewRequest body) {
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
			@RequestBody JobContractViews.InterviewRequest body) {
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

	/**
	 * Candidatura. O corpo traz a mensagem opcional e as respostas dos campos que o autor definiu —
	 * os obrigatorios sao validados aqui, e a candidatura e entregue ao empregador por e-mail e DM.
	 */
	@PostMapping("/{jobId}/applications")
	ResponseEntity<String> apply(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String jobId,
			@RequestBody(required = false) JobContractViews.ApplyRequest body) {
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

	/**
	 * Autosave do rascunho da candidatura: grava o que foi digitado até agora, sem validar
	 * obrigatórios (isso é do envio). Rascunho não é candidatura — o board não vê.
	 */
	@org.springframework.web.bind.annotation.PutMapping("/{jobId}/applications/draft")
	JobContractViews.DraftView saveDraft(@PathVariable String jobId,
			@org.springframework.web.bind.annotation.RequestBody(required = false) JobContractViews.DraftRequest body,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		JobApplicationDraft draft = jobService.saveDraft(jobId, user.id().value(),
			body == null || body.answers() == null ? Map.of() : body.answers());
		return new JobContractViews.DraftView(draft.updatedAt().toString());
	}

	/** O rascunho de quem pede nesta vaga; sem rascunho devolve 200 vazio, não 404. */
	@org.springframework.web.bind.annotation.GetMapping("/{jobId}/applications/draft")
	Object draft(@PathVariable String jobId,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return jobService.draftOf(jobId, user.id().value())
			.map(draft -> (Object) new JobContractViews.DraftBodyView(draft.answers(), draft.updatedAt().toString()))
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

	private List<JobService.JobAnswerInput> toAnswerInputs(List<JobContractViews.AnswerRequest> answers) {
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

}