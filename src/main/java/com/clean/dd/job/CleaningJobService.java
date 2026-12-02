package com.clean.dd.job;

import com.clean.dd.owner.Property;
import com.clean.dd.reservation.Reservation;
import com.clean.dd.reservation.ReservationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/** Crée, replanifie et annule les ménages à partir des réservations reçues, avec leurs propositions aux agents. */
@Service
public class CleaningJobService {

	private final CleaningJobRepository cleaningJobRepository;
	private final JobAssignmentRepository jobAssignmentRepository;
	private final ReservationRepository reservationRepository;
	private final Clock clock;

	public CleaningJobService(CleaningJobRepository cleaningJobRepository,
							  JobAssignmentRepository jobAssignmentRepository,
							  ReservationRepository reservationRepository, Clock clock) {
		this.cleaningJobRepository = cleaningJobRepository;
		this.jobAssignmentRepository = jobAssignmentRepository;
		this.reservationRepository = reservationRepository;
		this.clock = clock;
	}

	/**
	 * Crée le ménage de la réservation, confié d'office (ACCEPTED) à l'agent du logement, ou le replanifie
	 * s'il existe (changement de logement : affectation retirée et refaite à l'agent du nouveau logement).
	 * Appelé par ReservationService.simulate : rejoint sa transaction (tout ou rien).
	 */
	@Transactional
	public void planFor(Reservation reservation) {
		Optional<CleaningJob> existing = cleaningJobRepository.findByReservationId(reservation.getId());
		if (existing.isEmpty()) {
			assignToAgent(cleaningJobRepository.save(CleaningJob.create(reservation, zone())));
		} else {
			CleaningJob job = existing.get();
			Property before = job.getProperty();
			job.reschedule(reservation, zone());
			if (!before.equals(job.getProperty())) {
				revokeCurrentAssignments(job);
				assignToAgent(job);
			}
		}
		refreshWindowEnds(reservation);
	}

	/** Réservation annulée : son ménage est annulé s'il n'a pas commencé, et sa proposition retirée. */
	@Transactional
	public void cancelFor(Reservation reservation) {
		cleaningJobRepository.findByReservationId(reservation.getId()).ifPresent(job -> {
			job.cancel();
			if (job.getStatus() == JobStatus.CANCELED) {
				revokeCurrentAssignments(job);
			}
		});
		refreshWindowEnds(reservation);
	}

	/** Affectation automatique (assigned_by vide, acceptée d'office) à l'agent actuel du ménage, s'il en a un. */
	private void assignToAgent(CleaningJob job) {
		if (job.getAssignedAgent() != null) {
			jobAssignmentRepository.save(JobAssignment.assignAutomatically(job, job.getAssignedAgent()));
		}
	}

	private void revokeCurrentAssignments(CleaningJob job) {
		jobAssignmentRepository.findByJobIdAndResponseIn(job.getId(), AssignmentResponse.CURRENT)
				.forEach(assignment -> assignment.revoke(clock.instant()));
	}

	/**
	 * Recalcule la fin de fenêtre des ménages pas encore commencés de la chambre :
	 * une réservation ajoutée, déplacée ou annulée change le check-in qui suit le ménage précédent.
	 */
	private void refreshWindowEnds(Reservation reservation) {
		List<LocalDate> checkIns = reservationRepository.findCheckInsOfRoom(
				reservation.getProperty().getId(), reservation.getRoomNumber(), Reservation.CANCELLED);
		cleaningJobRepository.findByRoomAndStatusIn(reservation.getProperty().getId(),
						reservation.getRoomNumber(), JobStatus.OPEN)
				.forEach(job -> job.updateWindowEnd(nextCheckIn(checkIns, job.getScheduledDate()), zone()));
	}

	private ZoneId zone() {
		return clock.getZone();
	}

	/** Premier check-in le jour du départ ou après (triés par date) ; vide s'il n'y en a pas. */
	private static LocalDate nextCheckIn(List<LocalDate> sortedCheckIns, LocalDate departure) {
		return sortedCheckIns.stream()
				.filter(checkIn -> !checkIn.isBefore(departure))
				.findFirst()
				.orElse(null);
	}
}
