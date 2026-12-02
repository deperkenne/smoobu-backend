package com.clean.dd.job;

import com.clean.dd.job.dto.CleaningJobResponse;
import com.clean.dd.shared.security.Caller;
import com.clean.dd.common.NotFoundException;
import com.clean.dd.user.Role;
import com.clean.dd.user.User;
import com.clean.dd.user.UserRepository;
import com.clean.dd.user.UserService;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Lectures des ménages : vue agent et vue dispatch. */
@Service
public class JobQueryService {

	private final CleaningJobRepository cleaningJobRepository;
	private final UserService userService;
	private final UserRepository userRepository;

	public JobQueryService(CleaningJobRepository cleaningJobRepository, UserService userService,
						   UserRepository userRepository) {
		this.cleaningJobRepository = cleaningJobRepository;
		this.userService = userService;
		this.userRepository = userRepository;
	}

	/** Ménages de l'agent connecté (retrouvé par le "sub" du jeton), entre deux dates facultatives. */
	@Transactional(readOnly = true)
	public List<CleaningJobResponse> listMine(Jwt jwt, LocalDate from, LocalDate to) {
		requireOrdered(from, to);
		User agent = userService.currentUser(jwt);
		return cleaningJobRepository.findByAgentInPeriod(agent.getId(), from, to).stream()
				.map(CleaningJobResponse::from)
				.toList();
	}

	/** ADMIN : tous les ménages ; CUSTOMER : ceux de ses logements. Jour et statut facultatifs. */
	@Transactional(readOnly = true)
	public List<CleaningJobResponse> listForDispatch(Caller caller, LocalDate date, JobStatus status) {
		String customerId = caller.admin() ? null : caller.customerId();
		return cleaningJobRepository.findForDispatch(customerId, date, status).stream()
				.map(CleaningJobResponse::from)
				.toList();
	}

	/** Ménages d'un agent : 404 s'il n'est pas un agent du customer connecté (sauf ADMIN). */
	@Transactional(readOnly = true)
	public List<CleaningJobResponse> listOfAgent(Caller caller, UUID agentId, LocalDate from, LocalDate to) {
		requireOrdered(from, to);
		(caller.admin() ? userRepository.findById(agentId) : userRepository.findByIdAndCustomerId(agentId, caller.customerId()))
				.filter(u -> u.getRole() == Role.AGENT)
				.orElseThrow(() -> new NotFoundException("Agent introuvable : " + agentId));
		return cleaningJobRepository.findByAgentInPeriod(agentId, from, to).stream()
				.map(CleaningJobResponse::from)
				.toList();
	}

	private static void requireOrdered(LocalDate from, LocalDate to) {
		if (from != null && to != null && from.isAfter(to)) {
			throw new IllegalArgumentException("'from' doit être antérieur ou égal à 'to'");
		}
	}
}
