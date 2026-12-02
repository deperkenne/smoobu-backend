package com.clean.dd.job;

import com.clean.dd.common.ConflictException;
import com.clean.dd.user.User;
import jakarta.persistence.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Proposition d'un ménage à un agent : association agent ↔ ménage dans le temps.
 * Un ménage peut être proposé à plusieurs agents successivement (refus, réaffectation) ;
 * cleaning_jobs.assigned_agent_id ne garde que l'agent actuel.
 */
@Entity
@Table(name = "job_assignments", indexes = {
		@Index(name = "idx_job_assignments_job", columnList = "job_id"),
		@Index(name = "idx_job_assignments_agent", columnList = "agent_id")
})
public class JobAssignment {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "job_id", nullable = false, updatable = false)
	private CleaningJob job;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "agent_id", nullable = false, updatable = false)
	private User agent;

	/** Qui a fait la proposition ; vide = affectation automatique (agent du logement). */
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "assigned_by", updatable = false)
	private User assignedBy;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private AssignmentResponse response;

	@Column(name = "decline_reason", length = 500)
	private String declineReason;

	@CreationTimestamp
	@Column(name = "assigned_at", nullable = false, updatable = false)
	private Instant assignedAt;

	@Column(name = "responded_at")
	private Instant respondedAt;

	protected JobAssignment() {
		// requis par JPA
	}

	/** Proposition en attente de réponse ; assignedBy vide = affectation automatique. */
	public static JobAssignment propose(CleaningJob job, User agent, User assignedBy) {
		JobAssignment assignment = new JobAssignment();
		assignment.job = Objects.requireNonNull(job, "job est obligatoire");
		assignment.agent = Objects.requireNonNull(agent, "agent est obligatoire");
		assignment.assignedBy = assignedBy;
		assignment.response = AssignmentResponse.PENDING;
		return assignment;
	}

	/** Affectation automatique à l'agent du logement : acceptée d'office, sans réponse de l'agent. */
	public static JobAssignment assignAutomatically(CleaningJob job, User agent) {
		JobAssignment assignment = propose(job, agent, null);
		assignment.response = AssignmentResponse.ACCEPTED;
		return assignment;
	}

	/** L'agent accepte la proposition. */
	public void accept(Instant now) {
		answer(AssignmentResponse.ACCEPTED, now);
	}

	/** L'agent décline la proposition, avec son motif. */
	public void decline(String reason, Instant now) {
		if (reason == null || reason.isBlank()) {
			throw new IllegalArgumentException("Le motif du refus est obligatoire");
		}
		answer(AssignmentResponse.DECLINED, now);
		declineReason = reason.strip();
	}

	private void answer(AssignmentResponse answer, Instant now) {
		if (response != AssignmentResponse.PENDING) {
			throw new ConflictException("Proposition déjà " + response);
		}
		response = answer;
		respondedAt = Objects.requireNonNull(now, "now");
	}

	/** Retire une proposition en cours ; une proposition déclinée ou déjà retirée ne change pas. */
	public void revoke(Instant now) {
		if (AssignmentResponse.CURRENT.contains(response)) {
			response = AssignmentResponse.REVOKED;
			respondedAt = Objects.requireNonNull(now, "now");
		}
	}

	public UUID getId() { return id; }
	public CleaningJob getJob() { return job; }
	public User getAgent() { return agent; }
	public User getAssignedBy() { return assignedBy; }
	public AssignmentResponse getResponse() { return response; }
	public String getDeclineReason() { return declineReason; }
	public Instant getAssignedAt() { return assignedAt; }
	public Instant getRespondedAt() { return respondedAt; }

	@Override
	public boolean equals(Object o) {
		if (this == o) return true;
		if (!(o instanceof JobAssignment other)) return false;
		return id != null && Objects.equals(id, other.id);
	}

	@Override
	public int hashCode() {
		return getClass().hashCode();
	}
}
