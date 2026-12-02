package com.clean.dd.job;

import com.clean.dd.common.ConflictException;
import com.clean.dd.common.NotFoundException;
import com.clean.dd.job.dto.CleaningJobResponse;
import com.clean.dd.shared.security.Caller;
import com.clean.dd.user.Role;
import com.clean.dd.user.User;
import com.clean.dd.user.UserRepository;
import com.clean.dd.user.UserService;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;

/**
 * Actions sur un ménage : l'agent accepte, décline, démarre, termine ;
 * le dispatch (customer ou admin) réaffecte. Chaque réponse d'agent est tracée dans job_assignments.
 */
@Service
public class JobCommandService {

	private final CleaningJobRepository cleaningJobRepository;
	private final JobAssignmentRepository jobAssignmentRepository;
	private final UserRepository userRepository;
	private final UserService userService;
	private final Clock clock;

	public JobCommandService(CleaningJobRepository cleaningJobRepository,
							 JobAssignmentRepository jobAssignmentRepository, UserRepository userRepository,
							 UserService userService, Clock clock) {
		this.cleaningJobRepository = cleaningJobRepository;
		this.jobAssignmentRepository = jobAssignmentRepository;
		this.userRepository = userRepository;
		this.userService = userService;
		this.clock = clock;
	}

	@Transactional
	public CleaningJobResponse accept(Jwt jwt, UUID jobId) {
		CleaningJob job = findMine(jwt, jobId);
		job.accept();
		pendingAssignmentOf(job).accept(clock.instant());
		return CleaningJobResponse.from(job);
	}

	@Transactional
	public CleaningJobResponse decline(Jwt jwt, UUID jobId, String reason) {
		CleaningJob job = findMine(jwt, jobId);
		job.decline();
		pendingAssignmentOf(job).decline(reason, clock.instant());
		return CleaningJobResponse.from(job);
	}

	@Transactional
	public CleaningJobResponse start(Jwt jwt, UUID jobId) {
		CleaningJob job = findMine(jwt, jobId);
		job.start(clock.instant(), LocalDate.now(clock));
		return CleaningJobResponse.from(job);
	}

	@Transactional
	public CleaningJobResponse complete(Jwt jwt, UUID jobId) {
		CleaningJob job = findMine(jwt, jobId);
		job.complete(clock.instant());
		return CleaningJobResponse.from(job);
	}

	/**
	 * Confie le ménage pas encore commencé à un agent actif du même customer que le logement :
	 * la proposition en cours est retirée, une nouvelle est faite (assigned_by = l'appelant s'il est un user).
	 */
	@Transactional
	public CleaningJobResponse reassign(Caller caller, UUID jobId, UUID agentId) {
		CleaningJob job = cleaningJobRepository.findDetailedById(jobId)
				.filter(j -> caller.canAccess(j.getProperty().getCustomer()))
				.orElseThrow(() -> notFound(jobId));
		User agent = userRepository.findByIdAndCustomerId(agentId, job.getProperty().getOwner().getCustomerId())
				.filter(u -> u.getRole() == Role.AGENT && u.isActive())
				.orElseThrow(() -> new NotFoundException("Agent introuvable : " + agentId));
		job.reassignTo(agent);
		jobAssignmentRepository.findByJobIdAndResponseIn(job.getId(), AssignmentResponse.CURRENT)
				.forEach(assignment -> assignment.revoke(clock.instant()));
		User assignedBy = userRepository.findByKeycloakId(caller.customerId()).orElse(null);
		jobAssignmentRepository.save(JobAssignment.propose(job, agent, assignedBy));
		return CleaningJobResponse.from(job);
	}

	/** Ménage dont l'agent connecté est l'agent actuel ; sinon 404 sans en dire plus. */
	private CleaningJob findMine(Jwt jwt, UUID jobId) {
		User agent = userService.currentUser(jwt);
		return cleaningJobRepository.findDetailedById(jobId)
				.filter(j -> j.getAssignedAgent() != null && j.getAssignedAgent().getId().equals(agent.getId()))
				.orElseThrow(() -> notFound(jobId));
	}

	private JobAssignment pendingAssignmentOf(CleaningJob job) {
		return jobAssignmentRepository.findByJobIdAndResponseIn(job.getId(), Set.of(AssignmentResponse.PENDING))
				.stream()
				.filter(a -> a.getAgent().equals(job.getAssignedAgent()))
				.findFirst()
				.orElseThrow(() -> new ConflictException("Aucune proposition en attente pour ce ménage"));
	}

	private static NotFoundException notFound(UUID jobId) {
		return new NotFoundException("Ménage introuvable : " + jobId);
	}
}
