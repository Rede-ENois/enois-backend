package com.socialcoisa.rede.jobs.adapters.in.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.jobs.application.SalarySurveyService;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/**
 * Régua contínua de cargos e salários (#1402). O relatório é aberto; responder exige perfil
 * profissional ativo (quem responde é quem já se apresenta como profissional na plataforma).
 */
@RestController
@RequestMapping("/jobs/salary-survey")
class SalarySurveyController {

	private final SalarySurveyService survey;
	private final CurrentUserResolver currentUserResolver;

	SalarySurveyController(SalarySurveyService survey, CurrentUserResolver currentUserResolver) {
		this.survey = survey;
		this.currentUserResolver = currentUserResolver;
	}

	/** A régua: a própria resposta (se houver), o relatório do mês e quantas pessoas responderam. */
	@GetMapping
	SalarySurveyService.MyState mine(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return survey.mine(user.id().value());
	}

	@PutMapping
	SalarySurveyService.MyState answer(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestBody(required = false) SalarySurveyService.NewAnswer body) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return survey.submit(user.id().value(), body);
	}

	/** O relatório do mês pedido (o atual por padrão). Não precisa de sessão. */
	@GetMapping("/relatorio")
	SalarySurveyService.MonthlyReport report(@RequestParam(required = false) Integer ano,
			@RequestParam(required = false) Integer mes) {
		return survey.report(ano, mes);
	}
}
