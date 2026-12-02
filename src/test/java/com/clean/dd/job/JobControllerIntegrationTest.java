package com.clean.dd.job;

import com.clean.dd.customer.Customer;
import com.clean.dd.customer.CustomerRepository;
import com.clean.dd.owner.PropertyRepository;
import com.clean.dd.reservation.ReservationRepository;
import com.clean.dd.user.Role;
import com.clean.dd.user.User;
import com.clean.dd.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import static com.clean.dd.TestJwt.OWNER_SUB;
import static com.clean.dd.TestJwt.admin;
import static com.clean.dd.TestJwt.agent;
import static com.clean.dd.TestJwt.customer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Routes /api/me/jobs (agent) et /api/jobs (dispatch). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class JobControllerIntegrationTest {

	private static final String LOFT = "Loft Routes Nürnberg";
	private static final String AGENT_SUB = "agent-routes-sub";
	private static final String OTHER_AGENT_SUB = "agent-routes-other-sub";
	/** Départ passé : le ménage peut démarrer. */
	private static final String PAST_DEPARTURE = "2026-01-05";
	/** Départ futur : le ménage ne peut pas encore démarrer. */
	private static final String FUTURE_DEPARTURE = "2030-01-05";

	@Autowired
	private MockMvc mockMvc;
	@Autowired
	private CustomerRepository customerRepository;
	@Autowired
	private PropertyRepository propertyRepository;
	@Autowired
	private UserRepository userRepository;
	@Autowired
	private ReservationRepository reservationRepository;
	@Autowired
	private CleaningJobRepository cleaningJobRepository;
	@Autowired
	private JobAssignmentRepository jobAssignmentRepository;

	private User anna;
	private User ben;

	@BeforeEach
	void setUp() throws Exception {
		mockMvc.perform(post("/api/owners").with(customer(OWNER_SUB)).contentType(MediaType.APPLICATION_JSON).content("""
						{"name": "Max Muster",
						 "properties": [{"name": "Loft", "emailLabel": "%s", "city": "Nürnberg",
						                 "rooms": [{"number": "101", "price": 45}]}]}
						""".formatted(LOFT)))
				.andExpect(status().isCreated());
		Customer owner = customerRepository.findById(OWNER_SUB).orElseThrow();
		anna = userRepository.save(User.create(owner, AGENT_SUB, "anna-routes@example.com", "Anna Agent", null, Role.AGENT));
		ben = userRepository.save(User.create(owner, OTHER_AGENT_SUB, "ben-routes@example.com", "Ben Agent", null, Role.AGENT));
		propertyRepository.findByEmailLabel(LOFT).orElseThrow().assignTo(anna);
	}

	@Test
	void agent_startsAndCompletesHisJobAcceptedByDefault() throws Exception {
		UUID jobId = simulateJob("RT-BK-1", "2026-01-01", PAST_DEPARTURE);

		mockMvc.perform(get("/api/me/jobs").with(agent(AGENT_SUB)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$", hasSize(1)))
				.andExpect(jsonPath("$[0].id").value(jobId.toString()))
				.andExpect(jsonPath("$[0].status").value("ACCEPTED"))
				.andExpect(jsonPath("$[0].scheduledDate").value(PAST_DEPARTURE))
				.andExpect(jsonPath("$[0].propertyName").value("Loft"))
				.andExpect(jsonPath("$[0].city").value("Nürnberg"))
				.andExpect(jsonPath("$[0].bookingReference").value("RT-BK-1"))
				.andExpect(jsonPath("$[0].roomNumber").value("101"))
				.andExpect(jsonPath("$[0].agentName").value("Anna Agent"));

		act(AGENT_SUB, jobId, "accept").andExpect(status().isConflict());
		act(AGENT_SUB, jobId, "start").andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("IN_PROGRESS"))
				.andExpect(jsonPath("$.startedAt").isNotEmpty());
		act(AGENT_SUB, jobId, "complete").andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("COMPLETED"))
				.andExpect(jsonPath("$.completedAt").isNotEmpty());

		JobAssignment assignment = assignmentsOf(jobId).getFirst();
		assertThat(assignment.getResponse()).isEqualTo(AssignmentResponse.ACCEPTED);
		assertThat(assignment.getRespondedAt()).isNull();
	}

	@Test
	void agent_listFiltersByDepartureDates() throws Exception {
		simulateJob("RT-BK-1", "2026-01-01", PAST_DEPARTURE);
		simulateJob("RT-BK-2", "2030-01-01", FUTURE_DEPARTURE);

		mockMvc.perform(get("/api/me/jobs").param("from", "2029-01-01").with(agent(AGENT_SUB)))
				.andExpect(jsonPath("$", hasSize(1)))
				.andExpect(jsonPath("$[0].bookingReference").value("RT-BK-2"));
		mockMvc.perform(get("/api/me/jobs").param("from", "2030-02-01").param("to", "2030-01-01").with(agent(AGENT_SUB)))
				.andExpect(status().isBadRequest());
	}

	@Test
	void agent_acceptsOrDeclinesJobReassignedToHim() throws Exception {
		UUID jobId = simulateJob("RT-BK-1", "2026-01-01", PAST_DEPARTURE);
		reassign(jobId, anna.getId()).andExpect(status().isOk());

		mockMvc.perform(post("/api/me/jobs/{id}/decline", jobId).with(agent(AGENT_SUB))
						.contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"  \"}"))
				.andExpect(status().isBadRequest());
		mockMvc.perform(post("/api/me/jobs/{id}/decline", jobId).with(agent(AGENT_SUB))
						.contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"Malade\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("DECLINED"));

		JobAssignment assignment = assignmentsOf(jobId).getLast();
		assertThat(assignment.getResponse()).isEqualTo(AssignmentResponse.DECLINED);
		assertThat(assignment.getDeclineReason()).isEqualTo("Malade");

		reassign(jobId, anna.getId()).andExpect(status().isOk());
		act(AGENT_SUB, jobId, "accept").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACCEPTED"));
		assertThat(assignmentsOf(jobId).getLast().getRespondedAt()).isNotNull();
	}

	@Test
	void agent_wrongTransitionsAreConflicts() throws Exception {
		UUID future = simulateJob("RT-BK-2", "2030-01-01", FUTURE_DEPARTURE);

		act(AGENT_SUB, future, "start").andExpect(status().isConflict());
		act(AGENT_SUB, future, "accept").andExpect(status().isConflict());
		act(AGENT_SUB, future, "complete").andExpect(status().isConflict());
		mockMvc.perform(post("/api/me/jobs/{id}/decline", future).with(agent(AGENT_SUB))
						.contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"Malade\"}"))
				.andExpect(status().isConflict());
	}

	@Test
	void agent_cannotSeeOrActOnJobOfAnotherAgent() throws Exception {
		UUID jobId = simulateJob("RT-BK-1", "2026-01-01", PAST_DEPARTURE);

		mockMvc.perform(get("/api/me/jobs").with(agent(OTHER_AGENT_SUB))).andExpect(jsonPath("$", hasSize(0)));
		act(OTHER_AGENT_SUB, jobId, "accept").andExpect(status().isNotFound());
		mockMvc.perform(get("/api/me/jobs").with(customer(OWNER_SUB))).andExpect(status().isForbidden());
	}

	@Test
	void dispatch_listsJobsOfTheCustomerWithFilters() throws Exception {
		simulateJob("RT-BK-1", "2026-01-01", PAST_DEPARTURE);
		simulateJob("RT-BK-2", "2030-01-01", FUTURE_DEPARTURE);

		mockMvc.perform(get("/api/jobs").with(customer(OWNER_SUB)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$", hasSize(2)))
				.andExpect(jsonPath("$[0].bookingReference").value("RT-BK-1"));
		mockMvc.perform(get("/api/jobs").param("date", FUTURE_DEPARTURE).with(customer(OWNER_SUB)))
				.andExpect(jsonPath("$", hasSize(1)))
				.andExpect(jsonPath("$[0].bookingReference").value("RT-BK-2"));
		mockMvc.perform(get("/api/jobs").param("status", "ACCEPTED").with(admin()))
				.andExpect(jsonPath("$[?(@.bookingReference == 'RT-BK-1')]", hasSize(1)));
		mockMvc.perform(get("/api/jobs").param("status", "COMPLETED").with(customer(OWNER_SUB)))
				.andExpect(jsonPath("$", hasSize(0)));
		mockMvc.perform(get("/api/jobs").with(customer("other-customer-sub")))
				.andExpect(jsonPath("$", hasSize(0)));
		mockMvc.perform(get("/api/jobs").with(agent(AGENT_SUB))).andExpect(status().isForbidden());
	}

	@Test
	void dispatch_listsJobsOfOneAgentOfTheCustomer() throws Exception {
		simulateJob("RT-BK-1", "2026-01-01", PAST_DEPARTURE);
		simulateJob("RT-BK-2", "2030-01-01", FUTURE_DEPARTURE);

		mockMvc.perform(get("/api/jobs/agents/{agentId}", anna.getId()).with(customer(OWNER_SUB)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$", hasSize(2)))
				.andExpect(jsonPath("$[0].agentName").value("Anna Agent"));
		mockMvc.perform(get("/api/jobs/agents/{agentId}", anna.getId()).param("from", "2029-01-01")
						.with(customer(OWNER_SUB)))
				.andExpect(jsonPath("$", hasSize(1)))
				.andExpect(jsonPath("$[0].bookingReference").value("RT-BK-2"));
		mockMvc.perform(get("/api/jobs/agents/{agentId}", ben.getId()).with(customer(OWNER_SUB)))
				.andExpect(jsonPath("$", hasSize(0)));
		mockMvc.perform(get("/api/jobs/agents/{agentId}", anna.getId()).with(admin()))
				.andExpect(jsonPath("$", hasSize(2)));
		mockMvc.perform(get("/api/jobs/agents/{agentId}", anna.getId()).with(customer("other-customer-sub")))
				.andExpect(status().isNotFound());
		mockMvc.perform(get("/api/jobs/agents/{agentId}", UUID.randomUUID()).with(customer(OWNER_SUB)))
				.andExpect(status().isNotFound());
		mockMvc.perform(get("/api/jobs/agents/{agentId}", anna.getId()).with(agent(AGENT_SUB)))
				.andExpect(status().isForbidden());
	}

	@Test
	void dispatch_reassignsDeclinedJobToAnotherAgent() throws Exception {
		UUID jobId = simulateJob("RT-BK-1", "2026-01-01", PAST_DEPARTURE);
		reassign(jobId, anna.getId()).andExpect(status().isOk());
		mockMvc.perform(post("/api/me/jobs/{id}/decline", jobId).with(agent(AGENT_SUB))
						.contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"Malade\"}"))
				.andExpect(status().isOk());

		reassign(jobId, ben.getId())
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("PENDING"))
				.andExpect(jsonPath("$.agentId").value(ben.getId().toString()));

		List<JobAssignment> assignments = assignmentsOf(jobId);
		assertThat(assignments).extracting(JobAssignment::getResponse)
				.containsExactly(AssignmentResponse.REVOKED, AssignmentResponse.DECLINED, AssignmentResponse.PENDING);
		assertThat(assignments.get(2).getAgent().getId()).isEqualTo(ben.getId());
		act(OTHER_AGENT_SUB, jobId, "accept").andExpect(status().isOk());
		act(AGENT_SUB, jobId, "accept").andExpect(status().isNotFound());
	}

	@Test
	void dispatch_reassignAcceptedJobRevokesThePreviousAssignment() throws Exception {
		UUID jobId = simulateJob("RT-BK-1", "2026-01-01", PAST_DEPARTURE);

		reassign(jobId, ben.getId()).andExpect(status().isOk());

		assertThat(assignmentsOf(jobId)).extracting(JobAssignment::getResponse)
				.containsExactly(AssignmentResponse.REVOKED, AssignmentResponse.PENDING);
	}

	@Test
	void dispatch_reassignRejectsUnknownAgentStartedJobAndOtherCustomer() throws Exception {
		UUID jobId = simulateJob("RT-BK-1", "2026-01-01", PAST_DEPARTURE);

		reassign(jobId, UUID.randomUUID()).andExpect(status().isNotFound());
		mockMvc.perform(post("/api/jobs/{id}/reassign", jobId).with(customer("other-customer-sub"))
						.contentType(MediaType.APPLICATION_JSON).content("{\"agentId\": \"%s\"}".formatted(ben.getId())))
				.andExpect(status().isNotFound());
		mockMvc.perform(post("/api/jobs/{id}/reassign", jobId).with(customer(OWNER_SUB))
						.contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isBadRequest());

		act(AGENT_SUB, jobId, "start").andExpect(status().isOk());
		reassign(jobId, ben.getId()).andExpect(status().isConflict());
	}

	private UUID simulateJob(String bookingReference, String arrival, String departure) throws Exception {
		mockMvc.perform(post("/api/reservations/simulate").with(admin()).contentType(MediaType.APPLICATION_JSON).content("""
						[{"emailLabel": "%s", "roomNumber": "101", "bookingReference": "%s",
						  "arrivalDate": "%s", "departureDate": "%s", "channel": "Airbnb", "status": "confirmed"}]
						""".formatted(LOFT, bookingReference, arrival, departure)))
				.andExpect(status().isOk());
		Long reservationId = reservationRepository.findByBookingNumber(bookingReference).orElseThrow().getId();
		return cleaningJobRepository.findByReservationId(reservationId).orElseThrow().getId();
	}

	private ResultActions act(String agentSub, UUID jobId, String action) throws Exception {
		return mockMvc.perform(post("/api/me/jobs/{id}/" + action, jobId).with(agent(agentSub)));
	}

	private ResultActions reassign(UUID jobId, UUID agentId) throws Exception {
		return mockMvc.perform(post("/api/jobs/{id}/reassign", jobId).with(customer(OWNER_SUB))
				.contentType(MediaType.APPLICATION_JSON).content("{\"agentId\": \"%s\"}".formatted(agentId)));
	}

	private List<JobAssignment> assignmentsOf(UUID jobId) {
		return jobAssignmentRepository.findByJobIdOrderByAssignedAt(jobId);
	}
}
