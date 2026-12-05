package com.socialcoisa.rede.jobs.adapters.in.web;

import java.util.List;
import java.util.Map;

import com.socialcoisa.rede.profile.application.NameStyleView;

/**
 * Os tipos que o contrato de vagas devolve.
 *
 * <p>Ficam fora do controller porque o recurso que os produz é a diferença entre uma operação e
 * outra: a vaga ({@link JobView}) é lida pela listagem, pela busca e pelas externas; a candidatura
 * ({@link ApplicationView}) pela triagem e pelo candidato. A forma é o contrato — o JSON sai destes
 * records, e a ordem dos componentes é a ordem das chaves.</p>
 */
final class JobContractViews {

	private JobContractViews() {
	}

	record JobView(String id, String title, String company, String logo, String location, String type, String level,
			String salary, String currency, List<String> skills, String postedAt, int matchScore, boolean applied,
			boolean saved, boolean owner, int applicationsCount, AuthorView author,
			List<ApplicationFieldView> applicationFields, String status, String closedAt, String sourceType, String sourceUrl,
			String sourcePlatform, String applyEmail,
			// Valor estruturado da vaga nova (item 5 do backlog). `salaryLabel` já vem pronto
			// ("R$ 1.500 / mês" ou "de R$ 1.500 até R$ 2.000 / mês"); vagas antigas trazem só
			// o texto livre em `salary` e nulos aqui.
			String description, String salaryMin, String salaryMax, String salaryPeriod, String salaryLabel,
			boolean salaryNotInformed,
			// The company page the job is linked to (null when it is not linked).
			String companySlug,
			// Prazo de candidaturas (ISO-8601; nulo = sem prazo).
			String applicationDeadline,
			// Metadados estruturados das vagas externas (nulo nas internas): publicação, modelo de
			// trabalho, localidade, faixa numérica, atribuição e ciclo de vida.
			ExternalDetailsView externalDetails) {
	}

	/** Quem publicou a vaga, com o que sustenta a credibilidade dele. */
	record AuthorView(String id, String username, String name, String avatar, String headline, int reputation,
			boolean identityVerified, NameStyleView nameStyle) {
	}

	/** Condição vai junto: é o front que monta o formulário escondendo o campo não revelado. */
	record ApplicationFieldView(String id, String label, String type, boolean required, String visibleIfFieldId,
			String visibleIfValue) {
	}

	/**
	 * O que a fonte externa informou de estruturado. Campo nulo = a fonte não informou; nada aqui
	 * é inferido. `lastSeenAt` é a última verificação de que a vaga ainda existe na origem.
	 */
	record ExternalDetailsView(String publishedAt, String lastSeenAt, String employmentType, String level,
			String workModel, String city, String state, String country, java.math.BigDecimal salaryMinAmount,
			java.math.BigDecimal salaryMaxAmount, String salaryCurrency, String salaryPeriodCode,
			String attributionUrl, String expiresAt, String removedAt) {

		static ExternalDetailsView of(com.socialcoisa.rede.jobs.domain.ExternalJob job) {
			var details = job.details();
			if (details == null) {
				return null;
			}
			return new ExternalDetailsView(
				details.publishedAt() != null ? details.publishedAt().toString() : null,
				details.lastSeenAt() != null ? details.lastSeenAt().toString() : null,
				details.employmentType(), details.level(), details.workModel(), details.city(), details.state(),
				details.country(), details.salaryMinAmount(), details.salaryMaxAmount(), details.salaryCurrency(),
				details.salaryPeriodCode(), details.attributionUrl(),
				details.expiresAt() != null ? details.expiresAt().toString() : null,
				details.removedAt() != null ? details.removedAt().toString() : null);
		}
	}

	/** Corpo do envio: a confirmação é obrigatória e o texto extra é opcional. */
	record ExternalApplyRequest(Boolean confirmed, String message) {
	}

	/** Comprovante da candidatura enviada: para onde foi, com que assunto e se o anexo foi junto. */
	record ExternalApplicationView(String id, String externalJobId, String recipientEmail, String subject,
			boolean resumeAttached, String resumeName, String status, String appliedAt) {
	}

	/** Candidatura como o empregador ve: o retrato do candidato + as respostas. */
	record ApplicationView(String id, String jobId, String status, String appliedAt, int answersCount,
			CandidateView candidate, String message, List<AnswerView> answers, String feedback, String reviewedAt,
			InterviewView interview) {

		ApplicationView(String id, String jobId, String status, String appliedAt, int answersCount) {
			this(id, jobId, status, appliedAt, answersCount, null, null, List.of(), null, null, null);
		}

		ApplicationView(String id, String jobId, String status, String appliedAt, int answersCount,
				String feedback, String reviewedAt) {
			this(id, jobId, status, appliedAt, answersCount, null, null, List.of(), feedback, reviewedAt, null);
		}
	}

	record CandidateView(String userId, String name, String socialName, String username, String headline,
			String location, String avatar, List<String> skills, int experienceYears, int experiencesCount,
			int reputation, boolean identityVerified, String resumeUrl, String resumeName, String identity,
			String industry) {
	}

	record AnswerView(String label, String value) {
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

	record AnswerRequest(String fieldId, String value) {
	}

	/** Uma candidatura como o CANDIDATO a ve, com a etapa atual e a entrevista quando houver. */
	record MyApplicationView(String id, String jobId, String jobTitle, String jobCompany, String status,
			String stageName, String feedback, String reviewedAt, String appliedAt, InterviewView interview) {
	}

	/** O fluxo da vaga e o histórico da candidatura, sem nota interna nem avaliação. */
	record JourneyView(String applicationId, String jobId, String status, String feedback, String currentStageId,
			List<JourneyStageView> stages, List<JourneyStepView> steps) {

		static JourneyView of(com.socialcoisa.rede.jobs.application.SelectionProcessService.StageJourney journey) {
			return new JourneyView(journey.applicationId(), journey.jobId(), journey.status().name(),
				journey.feedback(), journey.currentStageId(),
				journey.flow().stream().map(JourneyStageView::of).toList(),
				journey.history().stream().map(JourneyStepView::of).toList());
		}
	}

	/** Uma etapa do fluxo como o candidato a vê: nome e ordem, sem id interno de outro recurso. */
	record JourneyStageView(String id, String name, int position) {

		static JourneyStageView of(com.socialcoisa.rede.jobs.domain.SelectionStage stage) {
			return new JourneyStageView(stage.id(), stage.name(), stage.position());
		}
	}

	/** Um passo do histórico do candidato: para onde foi, de que espécie, quando e com que contexto. */
	record JourneyStepView(String fromStageId, String toStageId, String kind, String note, String movedAt) {

		static JourneyStepView of(com.socialcoisa.rede.jobs.domain.StageMovement movement) {
			return new JourneyStepView(movement.fromStageId(), movement.toStageId(), movement.kind().name(),
				movement.note(), movement.movedAt().toString());
		}
	}

	/**
	 * Entrevista como a API devolve: instantes em ISO-8601 UTC e o fuso de quem marcou.
	 *
	 * <p>{@code conflicts} só vem preenchido no ato de marcar/reagendar: é o aviso do que já ocupa
	 * o horário na agenda de quem marcou. `null` quer dizer "não avaliado" (nas listas), distinto de
	 * lista vazia ("avaliado, nada conflita").</p>
	 */
	record InterviewView(String id, String applicationId, String jobId, String candidateId, String status,
			String startsAt, String endsAt, String timeZoneId, String notes, String createdAt, String updatedAt,
			String cancelledAt, List<ConflictView> conflicts) {

		static InterviewView of(com.socialcoisa.rede.jobs.domain.JobInterview interview) {
			return new InterviewView(interview.id(), interview.applicationId(), interview.jobId(),
				interview.candidateId(), interview.status().name(), interview.startsAt().toString(),
				interview.endsAt().toString(), interview.zone().getId(), interview.notes(),
				interview.createdAt().toString(), interview.updatedAt().toString(),
				interview.cancelledAt() == null ? null : interview.cancelledAt().toString(), null);
		}

		static InterviewView withConflicts(com.socialcoisa.rede.jobs.domain.JobInterview interview,
				List<com.socialcoisa.rede.calendar.application.CalendarAgendaItem> conflicts) {
			return new InterviewView(interview.id(), interview.applicationId(), interview.jobId(),
				interview.candidateId(), interview.status().name(), interview.startsAt().toString(),
				interview.endsAt().toString(), interview.zone().getId(), interview.notes(),
				interview.createdAt().toString(), interview.updatedAt().toString(),
				interview.cancelledAt() == null ? null : interview.cancelledAt().toString(),
				conflicts.stream().map(ConflictView::of).toList());
		}
	}

	/** Um compromisso que já ocupa o horário da entrevista, na agenda de quem marcou. */
	record ConflictView(String entryId, String title, String startsAt, String endsAt) {

		static ConflictView of(com.socialcoisa.rede.calendar.application.CalendarAgendaItem item) {
			return new ConflictView(item.entry().id(), item.entry().title(), item.entry().startsAt().toString(),
				item.entry().endsAt().toString());
		}
	}

}