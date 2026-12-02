package com.clean.dd.job;

import com.clean.dd.common.ConflictException;
import com.clean.dd.owner.Property;
import com.clean.dd.reservation.Reservation;
import com.clean.dd.user.User;
import jakarta.persistence.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Objects;
import java.util.UUID;

/**
 * Ménage d'un logement après le départ d'une réservation (un ménage par réservation).
 * Proposé à l'agent affecté au logement au moment de sa création.
 */
@Entity
@Table(name = "cleaning_jobs", indexes = {
		@Index(name = "idx_jobs_date_status", columnList = "scheduled_date, status"),
		@Index(name = "idx_jobs_agent_date", columnList = "assigned_agent_id, scheduled_date")
})
public class CleaningJob {

	/** Heure de départ des voyageurs : les réservations Smoobu n'ont que des dates. */
	static final LocalTime CHECK_OUT_TIME = LocalTime.of(10, 0);
	/** Heure d'arrivée des voyageurs suivants. */
	static final LocalTime CHECK_IN_TIME = LocalTime.of(15, 0);

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "property_id", nullable = false)
	private Property property;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "reservation_id", nullable = false, unique = true, updatable = false)
	private Reservation reservation;

	/** Jour du départ. */
	@Column(name = "scheduled_date", nullable = false)
	private LocalDate scheduledDate;

	/** Check-out : le ménage peut commencer. */
	@Column(name = "window_start", nullable = false)
	private Instant windowStart;

	/** Check-in suivant dans la même chambre ; vide s'il n'y a pas de réservation suivante. */
	@Column(name = "window_end")
	private Instant windowEnd;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private JobStatus status;

	/** Agent actuel ; vide si le logement n'a pas d'agent. */
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "assigned_agent_id")
	private User assignedAgent;

	@Column(name = "started_at")
	private Instant startedAt;

	@Column(name = "completed_at")
	private Instant completedAt;

	/** Verrou optimiste : deux modifications simultanées du même ménage ne s'écrasent pas. */
	@Version
	@Column(nullable = false)
	private int version;

	@CreationTimestamp
	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@UpdateTimestamp
	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	protected CleaningJob() {
		// requis par JPA
	}

	/**
	 * Ménage confié d'office à l'agent du logement : ACCEPTED par défaut.
	 * Logement sans agent : PENDING, en attente d'une affectation.
	 */
	public static CleaningJob create(Reservation reservation, ZoneId zone) {
		CleaningJob job = new CleaningJob();
		job.reservation = Objects.requireNonNull(reservation, "reservation est obligatoire");
		job.moveTo(reservation.getProperty());
		job.schedule(reservation.getCheckOut(), zone);
		return job;
	}

	/**
	 * Suit une réservation modifiée. Seul un ménage pas encore commencé change.
	 * Changement de logement : confié d'office à l'agent du nouveau logement (même règle qu'à la création).
	 */
	public void reschedule(Reservation reservation, ZoneId zone) {
		if (!status.isOpen()) {
			return;
		}
		if (!property.equals(reservation.getProperty())) {
			moveTo(reservation.getProperty());
		}
		schedule(reservation.getCheckOut(), zone);
	}

	/** Réservation annulée : un ménage déjà commencé ou terminé n'est pas annulé. */
	public void cancel() {
		if (status.isOpen()) {
			status = JobStatus.CANCELED;
		}
	}

	/** L'agent accepte le ménage proposé. */
	public void accept() {
		requireStatus(JobStatus.PENDING);
		status = JobStatus.ACCEPTED;
	}

	/** L'agent décline : le ménage attend une réaffectation. */
	public void decline() {
		requireStatus(JobStatus.PENDING);
		status = JobStatus.DECLINED;
	}

	/** L'agent démarre le ménage accepté, au plus tôt le jour du départ. */
	public void start(Instant now, LocalDate today) {
		requireStatus(JobStatus.ACCEPTED);
		if (today.isBefore(scheduledDate)) {
			throw new ConflictException("Le ménage ne peut pas démarrer avant le " + scheduledDate);
		}
		status = JobStatus.IN_PROGRESS;
		startedAt = Objects.requireNonNull(now, "now");
	}

	/** L'agent termine le ménage démarré. */
	public void complete(Instant now) {
		requireStatus(JobStatus.IN_PROGRESS);
		status = JobStatus.COMPLETED;
		completedAt = Objects.requireNonNull(now, "now");
	}

	/** Confie le ménage pas encore commencé à un autre agent (ou le repropose au même) : il redevient en attente. */
	public void reassignTo(User agent) {
		if (!status.isOpen()) {
			throw new ConflictException("Ménage " + status + " : il ne peut plus être réaffecté");
		}
		assignedAgent = Objects.requireNonNull(agent, "agent est obligatoire");
		status = JobStatus.PENDING;
	}

	private void requireStatus(JobStatus expected) {
		if (status != expected) {
			throw new ConflictException("Ménage " + status + " : action possible seulement en " + expected);
		}
	}

	/** Fin de la fenêtre : jour d'arrivée suivant à l'heure de check-in, ou vide. */
	public void updateWindowEnd(LocalDate nextCheckIn, ZoneId zone) {
		windowEnd = nextCheckIn == null ? null : nextCheckIn.atTime(CHECK_IN_TIME).atZone(zone).toInstant();
	}

	/** Rattache au logement et le confie d'office à son agent (ACCEPTED), ou PENDING s'il n'en a pas. */
	private void moveTo(Property property) {
		this.property = Objects.requireNonNull(property, "property est obligatoire");
		this.assignedAgent = property.getUser();
		this.status = assignedAgent == null ? JobStatus.PENDING : JobStatus.ACCEPTED;
	}

	private void schedule(LocalDate departure, ZoneId zone) {
		scheduledDate = Objects.requireNonNull(departure, "la date de départ est obligatoire");
		windowStart = departure.atTime(CHECK_OUT_TIME).atZone(zone).toInstant();
	}

	public UUID getId() { return id; }
	public Property getProperty() { return property; }
	public Reservation getReservation() { return reservation; }
	public LocalDate getScheduledDate() { return scheduledDate; }
	public Instant getWindowStart() { return windowStart; }
	public Instant getWindowEnd() { return windowEnd; }
	public JobStatus getStatus() { return status; }
	public User getAssignedAgent() { return assignedAgent; }
	public Instant getStartedAt() { return startedAt; }
	public Instant getCompletedAt() { return completedAt; }
	public int getVersion() { return version; }
	public Instant getCreatedAt() { return createdAt; }
	public Instant getUpdatedAt() { return updatedAt; }

	@Override
	public boolean equals(Object o) {
		if (this == o) return true;
		if (!(o instanceof CleaningJob other)) return false;
		return id != null && Objects.equals(id, other.id);
	}

	@Override
	public int hashCode() {
		return getClass().hashCode();
	}
}
