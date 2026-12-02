package com.clean.dd.job;

import com.clean.dd.common.ConflictException;
import com.clean.dd.customer.Customer;
import com.clean.dd.owner.Owner;
import com.clean.dd.owner.Property;
import com.clean.dd.reservation.Reservation;
import com.clean.dd.user.Role;
import com.clean.dd.user.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CleaningJobTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
	private static final LocalDate ARRIVAL = LocalDate.of(2026, 12, 1);
	private static final LocalDate DEPARTURE = LocalDate.of(2026, 12, 3);

	private Customer customer;
	private Owner owner;
	private Property property;
	private User agent;

	@BeforeEach
	void setUp() {
		customer = Customer.register("sub-1", "c1@example.com", "c1");
		owner = Owner.create(customer, "Max Muster", null, null);
		property = propertyWithAgent("Loft Nürnberg");
		agent = property.getUser();
	}

	private Property propertyWithAgent(String emailLabel) {
		Property p = Property.create(owner, "Loft", emailLabel, null, null, null);
		ReflectionTestUtils.setField(p, "id", UUID.randomUUID());
		User u = User.create(customer, "kc-" + emailLabel, emailLabel + "@example.com", "Agent " + emailLabel, null, Role.AGENT);
		ReflectionTestUtils.setField(u, "id", UUID.randomUUID());
		p.assignTo(u);
		return p;
	}

	private static Reservation reservation(Property property, LocalDate arrival, LocalDate departure) {
		return Reservation.create(property, "101", null, "BK-1", arrival, "Dienstag", departure, "Airbnb", "confirmed");
	}

	/** Ménage en attente de réponse de l'agent : réaffecté par le dispatch. */
	private CleaningJob pendingJob() {
		CleaningJob job = CleaningJob.create(reservation(property, ARRIVAL, DEPARTURE), BERLIN);
		job.reassignTo(agent);
		return job;
	}

	@Test
	void create_isAcceptedByDefaultForTheAgentOfThePropertyOnDepartureDay() {
		Reservation reservation = reservation(property, ARRIVAL, DEPARTURE);

		CleaningJob job = CleaningJob.create(reservation, BERLIN);

		assertThat(job.getStatus()).isEqualTo(JobStatus.ACCEPTED);
		assertThat(job.getProperty()).isSameAs(property);
		assertThat(job.getReservation()).isSameAs(reservation);
		assertThat(job.getAssignedAgent()).isSameAs(agent);
		assertThat(job.getScheduledDate()).isEqualTo(DEPARTURE);
		// 10:00 à Nürnberg en décembre = 09:00 UTC
		assertThat(job.getWindowStart()).isEqualTo(Instant.parse("2026-12-03T09:00:00Z"));
		assertThat(job.getWindowEnd()).isNull();
		assertThat(job.getStartedAt()).isNull();
		assertThat(job.getCompletedAt()).isNull();
	}

	@Test
	void create_withoutAgentOnProperty_isPendingWithoutAssignedAgent() {
		property.unassign();

		CleaningJob job = CleaningJob.create(reservation(property, ARRIVAL, DEPARTURE), BERLIN);

		assertThat(job.getAssignedAgent()).isNull();
		assertThat(job.getStatus()).isEqualTo(JobStatus.PENDING);
	}

	@Test
	void updateWindowEnd_usesCheckInTimeOrClearsIt() {
		CleaningJob job = CleaningJob.create(reservation(property, ARRIVAL, DEPARTURE), BERLIN);

		job.updateWindowEnd(DEPARTURE, BERLIN);
		// 15:00 à Nürnberg en décembre = 14:00 UTC
		assertThat(job.getWindowEnd()).isEqualTo(Instant.parse("2026-12-03T14:00:00Z"));

		job.updateWindowEnd(null, BERLIN);
		assertThat(job.getWindowEnd()).isNull();
	}

	@Test
	void reschedule_movesDateAndKeepsStatusAndAgentOnSameProperty() {
		Reservation reservation = reservation(property, ARRIVAL, DEPARTURE);
		CleaningJob job = CleaningJob.create(reservation, BERLIN);
		ReflectionTestUtils.setField(job, "status", JobStatus.ACCEPTED);
		reservation.update(property, "101", null, ARRIVAL, "Dienstag", DEPARTURE.plusDays(2), "Airbnb", "confirmed");

		job.reschedule(reservation, BERLIN);

		assertThat(job.getScheduledDate()).isEqualTo(DEPARTURE.plusDays(2));
		assertThat(job.getWindowStart()).isEqualTo(Instant.parse("2026-12-05T09:00:00Z"));
		assertThat(job.getStatus()).isEqualTo(JobStatus.ACCEPTED);
		assertThat(job.getAssignedAgent()).isSameAs(agent);
	}

	@Test
	void reschedule_onOtherProperty_isAcceptedByDefaultForItsAgent() {
		Reservation reservation = reservation(property, ARRIVAL, DEPARTURE);
		CleaningJob job = CleaningJob.create(reservation, BERLIN);
		job.reassignTo(agent);
		Property other = propertyWithAgent("Studio Fürth");
		reservation.update(other, "101", null, ARRIVAL, "Dienstag", DEPARTURE, "Airbnb", "confirmed");

		job.reschedule(reservation, BERLIN);

		assertThat(job.getProperty()).isSameAs(other);
		assertThat(job.getAssignedAgent()).isSameAs(other.getUser());
		assertThat(job.getStatus()).isEqualTo(JobStatus.ACCEPTED);
	}

	@Test
	void reschedule_doesNothingOnceStarted() {
		Reservation reservation = reservation(property, ARRIVAL, DEPARTURE);
		CleaningJob job = CleaningJob.create(reservation, BERLIN);
		ReflectionTestUtils.setField(job, "status", JobStatus.IN_PROGRESS);
		reservation.update(property, "101", null, ARRIVAL, "Dienstag", DEPARTURE.plusDays(2), "Airbnb", "confirmed");

		job.reschedule(reservation, BERLIN);

		assertThat(job.getScheduledDate()).isEqualTo(DEPARTURE);
	}

	@Test
	void cancel_cancelsOpenJob() {
		CleaningJob job = CleaningJob.create(reservation(property, ARRIVAL, DEPARTURE), BERLIN);

		job.cancel();

		assertThat(job.getStatus()).isEqualTo(JobStatus.CANCELED);
	}

	@Test
	void cancel_keepsStartedOrCompletedJob() {
		CleaningJob started = CleaningJob.create(reservation(property, ARRIVAL, DEPARTURE), BERLIN);
		ReflectionTestUtils.setField(started, "status", JobStatus.IN_PROGRESS);
		CleaningJob completed = CleaningJob.create(reservation(property, ARRIVAL, DEPARTURE), BERLIN);
		ReflectionTestUtils.setField(completed, "status", JobStatus.COMPLETED);

		started.cancel();
		completed.cancel();

		assertThat(started.getStatus()).isEqualTo(JobStatus.IN_PROGRESS);
		assertThat(completed.getStatus()).isEqualTo(JobStatus.COMPLETED);
	}

	@Test
	void acceptStartComplete_followTheStateMachine() {
		CleaningJob job = pendingJob();
		Instant started = Instant.parse("2026-12-03T10:00:00Z");
		Instant completed = Instant.parse("2026-12-03T12:00:00Z");

		job.accept();
		job.start(started, DEPARTURE);
		job.complete(completed);

		assertThat(job.getStatus()).isEqualTo(JobStatus.COMPLETED);
		assertThat(job.getStartedAt()).isEqualTo(started);
		assertThat(job.getCompletedAt()).isEqualTo(completed);
	}

	@Test
	void start_beforeDepartureDay_isConflict() {
		CleaningJob job = CleaningJob.create(reservation(property, ARRIVAL, DEPARTURE), BERLIN);

		assertThatThrownBy(() -> job.start(Instant.now(), DEPARTURE.minusDays(1)))
				.isInstanceOf(ConflictException.class);
		assertThat(job.getStatus()).isEqualTo(JobStatus.ACCEPTED);
	}

	@Test
	void wrongTransitions_areConflicts() {
		CleaningJob job = pendingJob();

		assertThatThrownBy(() -> job.start(Instant.now(), DEPARTURE)).isInstanceOf(ConflictException.class);
		assertThatThrownBy(() -> job.complete(Instant.now())).isInstanceOf(ConflictException.class);
		job.decline();
		assertThatThrownBy(job::accept).isInstanceOf(ConflictException.class);
		assertThatThrownBy(job::decline).isInstanceOf(ConflictException.class);
	}

	@Test
	void reassignTo_makesOpenJobPendingForTheNewAgent() {
		CleaningJob job = pendingJob();
		job.decline();
		User other = User.create(customer, "kc-other", "other@example.com", "Ben", null, Role.AGENT);

		job.reassignTo(other);

		assertThat(job.getAssignedAgent()).isSameAs(other);
		assertThat(job.getStatus()).isEqualTo(JobStatus.PENDING);
	}

	@Test
	void reassignTo_startedJob_isConflict() {
		CleaningJob job = CleaningJob.create(reservation(property, ARRIVAL, DEPARTURE), BERLIN);
		job.start(Instant.now(), DEPARTURE);

		assertThatThrownBy(() -> job.reassignTo(agent)).isInstanceOf(ConflictException.class);
	}
}
