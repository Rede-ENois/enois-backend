package com.socialcoisa.rede.jobs.adapters.in.web;

import java.util.List;

/**
 * A superfície do contrato de vagas com o cliente: todas as rotas de `/jobs/...` saem daqui para o
 * recurso que as serve.
 *
 * <ul>
 * <li>a vaga (publicar, listar, buscar, externas, ciclo de vida) é de {@link JobPostingController};</li>
 * <li>a candidatura (envio, rascunho, triagem, entrevista e lista do candidato) é de
 * {@link JobApplicationController};</li>
 * <li>a forma dos corpos — o JSON que sai de cada recurso — é de {@link JobContractViews}.</li>
 * </ul>
 *
 * <p>Esta classe fica sem rota e sem estado: é a âncora do contrato, para que a divisão por recurso
 * não deixe o pacote sem o ponto que os outros controllers citam ({@link InterviewSlotController},
 * {@link SelectionProcessController}) e a documentação aponta. A lista de rotas é a conferência de
 * que nenhuma se perdeu na divisão.</p>
 */
final class JobContractController {

	/** As rotas que este contrato expõe, por recurso. */
	static final List<String> ROTAS = List.of(
		"GET /jobs/{jobId}/applications",
		"POST /jobs",
		"GET /jobs",
		"GET /jobs/saved",
		"GET /jobs/platforms",
		"POST /jobs/external",
		"GET /jobs/external/mine",
		"GET /jobs/external/{externalJobId}/application",
		"POST /jobs/external/{externalJobId}/application",
		"GET /jobs/external/applications/mine",
		"DELETE /jobs/external/{externalJobId}",
		"GET /jobs/mine",
		"GET /jobs/applications",
		"GET /jobs/companies",
		"GET /jobs/{jobId}",
		"PUT /jobs/{jobId}",
		"GET /jobs/applications/mine",
		"GET /jobs/{jobId}/applications/{applicationId}/journey",
		"PATCH /jobs/{jobId}/applications/{applicationId}",
		"POST /jobs/{jobId}/applications/{applicationId}/interview",
		"PATCH /jobs/{jobId}/applications/{applicationId}/interview/{interviewId}",
		"DELETE /jobs/{jobId}/applications/{applicationId}/interview/{interviewId}",
		"GET /jobs/{jobId}/applications/{applicationId}/interview",
		"POST /jobs/{jobId}/close",
		"POST /jobs/{jobId}/reopen",
		"PUT /jobs/{jobId}/deadline",
		"DELETE /jobs/{jobId}",
		"POST /jobs/{jobId}/applications",
		"PUT /jobs/{jobId}/applications/draft",
		"GET /jobs/{jobId}/applications/draft",
		"POST /jobs/{jobId}/saves",
		"DELETE /jobs/{jobId}/saves");

	private JobContractController() {
	}
}
