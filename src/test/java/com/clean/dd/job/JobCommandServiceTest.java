package com.clean.dd.job;

import com.clean.dd.common.NotFoundException;
import com.clean.dd.customer.Customer;
import com.clean.dd.job.dto.CleaningJobResponse;
import com.clean.dd.owner.Owner;
import com.clean.dd.owner.Property;
import com.clean.dd.reservation.Reservation;
import com.clean.dd.shared.security.Caller;
import com.clean.dd.user.Role;
import com.clean.dd.user.User;
import com.clean.dd.user.UserRepository;
import com.clean.dd.user.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JobCommandServiceTest {

	private static final Instant NOW = Instant.parse("2026-12-01T08:00:00Z");
	private static final Caller ADMIN = new Caller("admin-sub", true);
	private static final Caller OWNING_CUSTOMER = new Caller("sub-1", false);
	private static final Caller OTHER_CUSTOMER = new Caller("sub-2", false);

	@Mock
	private CleaningJobRepository cleaningJobRepository;
	@Mock
	private JobAssignmentRepository jobAssignmentRepository;
	@Mock
	private UserRepository userRepository;
	@Mock
	private UserService userService;

	private JobCommandService service;
	private UUID jobId;
	private UUID agentId;
	private CleaningJob job;
	private User agent;
	private User dispatcher;

	@BeforeEach
	void setUp() {
		service = new JobCommandService(cleaningJobRepository, jobAssignmentRepository, userRepository,
				userService, Clock.fixed(NOW, ZoneOffset.UTC));
		jobId = UUID.randomUUID();
		agentId = UUID.randomUUID();
		Customer customer = Customer.register("sub-1", "c1@example.com", "c1");
		Property property = Property.create(Owner.create(customer, "Max", null, null), "Loft", "Loft Nürnberg",
				null, null, null);
		Reservation reservation = Reservation.create(property, "101", null, "BK-1",
				LocalDate.of(2026, 12, 1), "Dienstag", LocalDate.of(2026, 12, 3), "Airbnb", "confirmed");
		job = CleaningJob.create(reservation, ZoneId.of("Europe/Berlin"));
		ReflectionTestUtils.setField(job, "id", jobId);
		agent = User.create(customer, "kc-agent", "agent@example.com", "Anna Agent", null, Role.AGENT);
		dispatcher = User.create(customer, "sub-1", "sec@example.com", "Sara Sekretär", null, Role.SECRETARY);
	}

	private void jobFound() {
		when(cleaningJobRepository.findDetailedById(jobId)).thenReturn(Optional.of(job));
	}

	private void agentFound() {
		when(userRepository.findByIdAndCustomerId(agentId, "sub-1")).thenReturn(Optional.of(agent));
	}

	@Test
	void reassign_asOtherCustomer_throwsNotFound() {
		jobFound();

		assertThatThrownBy(() -> service.reassign(OTHER_CUSTOMER, jobId, agentId))
				.isInstanceOf(NotFoundException.class);

		verifyNoInteractions(userRepository, jobAssignmentRepository);
		assertThat(job.getAssignedAgent()).isNull();
	}

	@Test
	void reassign_unknownJob_throwsNotFound() {
		when(cleaningJobRepository.findDetailedById(jobId)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> service.reassign(OWNING_CUSTOMER, jobId, agentId))
				.isInstanceOf(NotFoundException.class);
	}

	@Test
	void reassign_asOwningCustomer_assignsAgentRevokesCurrentAndProposesNew() {
		jobFound();
		agentFound();
		JobAssignment previous = JobAssignment.propose(job, agent, null);
		when(jobAssignmentRepository.findByJobIdAndResponseIn(jobId, AssignmentResponse.CURRENT))
				.thenReturn(List.of(previous));
		when(userRepository.findByKeycloakId("sub-1")).thenReturn(Optional.of(dispatcher));

		CleaningJobResponse response = service.reassign(OWNING_CUSTOMER, jobId, agentId);

		assertThat(response).isNotNull();
		assertThat(job.getAssignedAgent()).isSameAs(agent);
		assertThat(job.getStatus()).isEqualTo(JobStatus.PENDING);
		assertThat(previous.getResponse()).isEqualTo(AssignmentResponse.REVOKED);
		assertThat(previous.getRespondedAt()).isEqualTo(NOW);
		ArgumentCaptor<JobAssignment> saved = ArgumentCaptor.forClass(JobAssignment.class);
		verify(jobAssignmentRepository).save(saved.capture());
		assertThat(saved.getValue().getJob()).isSameAs(job);
		assertThat(saved.getValue().getAgent()).isSameAs(agent);
		assertThat(saved.getValue().getAssignedBy()).isSameAs(dispatcher);
		assertThat(saved.getValue().getResponse()).isEqualTo(AssignmentResponse.PENDING);
	}

	@Test
	void reassign_asAdmin_worksOnAnyCustomersJobWithoutAssignedBy() {
		jobFound();
		agentFound();
		when(jobAssignmentRepository.findByJobIdAndResponseIn(jobId, AssignmentResponse.CURRENT))
				.thenReturn(List.of());
		when(userRepository.findByKeycloakId("admin-sub")).thenReturn(Optional.empty());

		service.reassign(ADMIN, jobId, agentId);

		assertThat(job.getAssignedAgent()).isSameAs(agent);
		ArgumentCaptor<JobAssignment> saved = ArgumentCaptor.forClass(JobAssignment.class);
		verify(jobAssignmentRepository).save(saved.capture());
		assertThat(saved.getValue().getAssignedBy()).isNull();
	}

	@Test
	void reassign_agentOfAnotherCustomer_throwsNotFound() {
		jobFound();
		when(userRepository.findByIdAndCustomerId(agentId, "sub-1")).thenReturn(Optional.empty());

		assertThatThrownBy(() -> service.reassign(OWNING_CUSTOMER, jobId, agentId))
				.isInstanceOf(NotFoundException.class);

		verify(jobAssignmentRepository, never()).save(any());
	}

	@Test
	void reassign_nonAgentUser_throwsNotFound() {
		jobFound();
		when(userRepository.findByIdAndCustomerId(agentId, "sub-1")).thenReturn(Optional.of(dispatcher));

		assertThatThrownBy(() -> service.reassign(OWNING_CUSTOMER, jobId, agentId))
				.isInstanceOf(NotFoundException.class);

		verify(jobAssignmentRepository, never()).save(any());
	}
}
