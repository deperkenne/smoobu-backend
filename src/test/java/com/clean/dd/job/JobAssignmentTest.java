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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JobAssignmentTest {

	private static final Instant NOW = Instant.parse("2026-12-01T08:00:00Z");

	private CleaningJob job;
	private User agent;
	private User secretary;

	@BeforeEach
	void setUp() {
		Customer customer = Customer.register("sub-1", "c1@example.com", "c1");
		Property property = Property.create(Owner.create(customer, "Max", null, null), "Loft", "Loft Nürnberg",
				null, null, null);
		agent = User.create(customer, "kc-agent", "agent@example.com", "Anna Agent", null, Role.AGENT);
		secretary = User.create(customer, "kc-sec", "sec@example.com", "Sara Sekretär", null, Role.SECRETARY);
		Reservation reservation = Reservation.create(property, "101", null, "BK-1",
				LocalDate.of(2026, 12, 1), "Dienstag", LocalDate.of(2026, 12, 3), "Airbnb", "confirmed");
		job = CleaningJob.create(reservation, ZoneId.of("Europe/Berlin"));
	}

	@Test
	void propose_isPendingWithoutAnswer() {
		JobAssignment assignment = JobAssignment.propose(job, agent, secretary);

		assertThat(assignment.getJob()).isSameAs(job);
		assertThat(assignment.getAgent()).isSameAs(agent);
		assertThat(assignment.getAssignedBy()).isSameAs(secretary);
		assertThat(assignment.getResponse()).isEqualTo(AssignmentResponse.PENDING);
		assertThat(assignment.getDeclineReason()).isNull();
		assertThat(assignment.getRespondedAt()).isNull();
	}

	@Test
	void propose_withoutAssignedBy_isAutomatic() {
		assertThat(JobAssignment.propose(job, agent, null).getAssignedBy()).isNull();
	}

	@Test
	void assignAutomatically_isAcceptedByDefaultWithoutAnswer() {
		JobAssignment assignment = JobAssignment.assignAutomatically(job, agent);

		assertThat(assignment.getAgent()).isSameAs(agent);
		assertThat(assignment.getAssignedBy()).isNull();
		assertThat(assignment.getResponse()).isEqualTo(AssignmentResponse.ACCEPTED);
		assertThat(assignment.getRespondedAt()).isNull();
	}

	@Test
	void propose_requiresJobAndAgent() {
		assertThatThrownBy(() -> JobAssignment.propose(null, agent, null)).isInstanceOf(NullPointerException.class);
		assertThatThrownBy(() -> JobAssignment.propose(job, null, null)).isInstanceOf(NullPointerException.class);
	}

	@Test
	void revoke_retiresPendingOrAcceptedAssignment() {
		JobAssignment pending = JobAssignment.propose(job, agent, null);
		JobAssignment accepted = JobAssignment.propose(job, agent, null);
		ReflectionTestUtils.setField(accepted, "response", AssignmentResponse.ACCEPTED);

		pending.revoke(NOW);
		accepted.revoke(NOW);

		assertThat(pending.getResponse()).isEqualTo(AssignmentResponse.REVOKED);
		assertThat(pending.getRespondedAt()).isEqualTo(NOW);
		assertThat(accepted.getResponse()).isEqualTo(AssignmentResponse.REVOKED);
	}

	@Test
	void revoke_keepsDeclinedAssignment() {
		JobAssignment declined = JobAssignment.propose(job, agent, null);
		ReflectionTestUtils.setField(declined, "response", AssignmentResponse.DECLINED);

		declined.revoke(NOW);

		assertThat(declined.getResponse()).isEqualTo(AssignmentResponse.DECLINED);
		assertThat(declined.getRespondedAt()).isNull();
	}

	@Test
	void accept_answersPendingAssignment() {
		JobAssignment assignment = JobAssignment.propose(job, agent, null);

		assignment.accept(NOW);

		assertThat(assignment.getResponse()).isEqualTo(AssignmentResponse.ACCEPTED);
		assertThat(assignment.getRespondedAt()).isEqualTo(NOW);
	}

	@Test
	void decline_keepsStrippedReason() {
		JobAssignment assignment = JobAssignment.propose(job, agent, null);

		assignment.decline("  Malade  ", NOW);

		assertThat(assignment.getResponse()).isEqualTo(AssignmentResponse.DECLINED);
		assertThat(assignment.getDeclineReason()).isEqualTo("Malade");
		assertThat(assignment.getRespondedAt()).isEqualTo(NOW);
	}

	@Test
	void decline_withoutReason_isRejected() {
		JobAssignment assignment = JobAssignment.propose(job, agent, null);

		assertThatThrownBy(() -> assignment.decline(" ", NOW)).isInstanceOf(IllegalArgumentException.class);
		assertThat(assignment.getResponse()).isEqualTo(AssignmentResponse.PENDING);
	}

	@Test
	void answer_onlyOnce() {
		JobAssignment assignment = JobAssignment.propose(job, agent, null);
		assignment.accept(NOW);

		assertThatThrownBy(() -> assignment.accept(NOW)).isInstanceOf(ConflictException.class);
		assertThatThrownBy(() -> assignment.decline("Malade", NOW)).isInstanceOf(ConflictException.class);
	}
}
