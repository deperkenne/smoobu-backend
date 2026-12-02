package com.clean.dd.job;

import com.clean.dd.customer.CustomerRepository;
import com.clean.dd.owner.Property;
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
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static com.clean.dd.TestJwt.OWNER_SUB;
import static com.clean.dd.TestJwt.admin;
import static com.clean.dd.TestJwt.customer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Une réservation reçue par simulate crée son ménage, proposé à l'agent du logement. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class CleaningJobIntegrationTest {

	private static final String LOFT = "Loft Jobs Nürnberg";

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

	private Property loft;
	private User agent;

	@BeforeEach
	void setUp() throws Exception {
		mockMvc.perform(post("/api/owners").with(customer(OWNER_SUB)).contentType(MediaType.APPLICATION_JSON).content("""
						{"name": "Max Muster",
						 "properties": [{"name": "Loft", "emailLabel": "%s",
						                 "rooms": [{"number": "101", "price": 45}, {"number": "102", "price": 50}]}]}
						""".formatted(LOFT)))
				.andExpect(status().isCreated());
		agent = userRepository.save(User.create(customerRepository.findById(OWNER_SUB).orElseThrow(),
				"kc-agent-jobs", "agent-jobs@example.com", "Anna Agent", null, Role.AGENT));
		loft = propertyRepository.findByEmailLabel(LOFT).orElseThrow();
		loft.assignTo(agent);
	}

	@Test
	void simulate_createsOneJobPerReservationForTheAgentOfTheProperty() throws Exception {
		simulate(body("101", "JOB-BK-1", "2026-12-01", "2026-12-03", "confirmed"),
				body("101", "JOB-BK-2", "2026-12-03", "2026-12-06", "confirmed"),
				body("102", "JOB-BK-3", "2026-12-04", "2026-12-05", "confirmed"));

		CleaningJob first = jobOf("JOB-BK-1");
		assertThat(first.getStatus()).isEqualTo(JobStatus.ACCEPTED);
		assertThat(first.getProperty().getId()).isEqualTo(loft.getId());
		assertThat(first.getAssignedAgent().getId()).isEqualTo(agent.getId());
		assertThat(first.getScheduledDate()).isEqualTo(LocalDate.of(2026, 12, 3));
		assertThat(first.getWindowStart()).isEqualTo(Instant.parse("2026-12-03T09:00:00Z"));
		// arrivée suivante dans la chambre 101 le même jour, à 15:00 (la chambre 102 ne compte pas)
		assertThat(first.getWindowEnd()).isEqualTo(Instant.parse("2026-12-03T14:00:00Z"));

		assertThat(jobOf("JOB-BK-2").getWindowEnd()).isNull();
		assertThat(jobOf("JOB-BK-3").getWindowEnd()).isNull();
		assertThat(cleaningJobRepository.count()).isEqualTo(3);
	}

	@Test
	void simulate_sameBookingTwice_reschedulesTheSameJob() throws Exception {
		simulate(body("101", "JOB-BK-1", "2026-12-01", "2026-12-03", "confirmed"));
		simulate(body("101", "JOB-BK-1", "2026-12-01", "2026-12-04", "confirmed"));

		assertThat(cleaningJobRepository.count()).isEqualTo(1);
		assertThat(jobOf("JOB-BK-1").getScheduledDate()).isEqualTo(LocalDate.of(2026, 12, 4));
	}

	@Test
	void simulate_cancelled_cancelsJobAndFreesWindowOfPreviousJob() throws Exception {
		simulate(body("101", "JOB-BK-1", "2026-12-01", "2026-12-03", "confirmed"),
				body("101", "JOB-BK-2", "2026-12-05", "2026-12-08", "confirmed"));
		assertThat(jobOf("JOB-BK-1").getWindowEnd()).isEqualTo(Instant.parse("2026-12-05T14:00:00Z"));

		simulate(body("101", "JOB-BK-2", "2026-12-05", "2026-12-08", "cancelled"));

		assertThat(jobOf("JOB-BK-2").getStatus()).isEqualTo(JobStatus.CANCELED);
		assertThat(jobOf("JOB-BK-1").getWindowEnd()).isNull();
	}

	@Test
	void simulate_reservationArrivingLater_setsWindowEndOfEarlierJob() throws Exception {
		simulate(body("101", "JOB-BK-1", "2026-12-01", "2026-12-03", "confirmed"));
		assertThat(jobOf("JOB-BK-1").getWindowEnd()).isNull();

		simulate(body("101", "JOB-BK-2", "2026-12-04", "2026-12-06", "confirmed"));

		assertThat(jobOf("JOB-BK-1").getWindowEnd()).isEqualTo(Instant.parse("2026-12-04T14:00:00Z"));
	}

	@Test
	void simulate_assignsNewJobToTheAgentOfThePropertyAcceptedByDefault() throws Exception {
		simulate(body("101", "JOB-BK-1", "2026-12-01", "2026-12-03", "confirmed"));

		List<JobAssignment> assignments = assignmentsOf("JOB-BK-1");
		assertThat(assignments).hasSize(1);
		JobAssignment assignment = assignments.getFirst();
		assertThat(assignment.getAgent().getId()).isEqualTo(agent.getId());
		assertThat(assignment.getAssignedBy()).isNull();
		assertThat(assignment.getResponse()).isEqualTo(AssignmentResponse.ACCEPTED);
		assertThat(assignment.getAssignedAt()).isNotNull();
		assertThat(assignment.getRespondedAt()).isNull();
	}

	@Test
	void simulate_rescheduleOnSameProperty_keepsTheSameAssignment() throws Exception {
		simulate(body("101", "JOB-BK-1", "2026-12-01", "2026-12-03", "confirmed"));
		simulate(body("101", "JOB-BK-1", "2026-12-01", "2026-12-04", "confirmed"));

		assertThat(assignmentsOf("JOB-BK-1")).singleElement()
				.extracting(JobAssignment::getResponse).isEqualTo(AssignmentResponse.ACCEPTED);
	}

	@Test
	void simulate_cancelled_revokesTheAssignment() throws Exception {
		simulate(body("101", "JOB-BK-1", "2026-12-01", "2026-12-03", "confirmed"));

		simulate(body("101", "JOB-BK-1", "2026-12-01", "2026-12-03", "cancelled"));

		JobAssignment assignment = assignmentsOf("JOB-BK-1").getFirst();
		assertThat(assignment.getResponse()).isEqualTo(AssignmentResponse.REVOKED);
		assertThat(assignment.getRespondedAt()).isNotNull();
	}

	@Test
	void simulate_propertyWithoutAgent_createsJobWithoutAssignment() throws Exception {
		loft.unassign();

		simulate(body("101", "JOB-BK-1", "2026-12-01", "2026-12-03", "confirmed"));

		assertThat(jobOf("JOB-BK-1").getAssignedAgent()).isNull();
		assertThat(jobOf("JOB-BK-1").getStatus()).isEqualTo(JobStatus.PENDING);
		assertThat(assignmentsOf("JOB-BK-1")).isEmpty();
	}

	private List<JobAssignment> assignmentsOf(String bookingReference) {
		return jobAssignmentRepository.findByJobIdOrderByAssignedAt(jobOf(bookingReference).getId());
	}

	private CleaningJob jobOf(String bookingReference) {
		Long reservationId = reservationRepository.findByBookingNumber(bookingReference).orElseThrow().getId();
		return cleaningJobRepository.findByReservationId(reservationId).orElseThrow();
	}

	private void simulate(String... bodies) throws Exception {
		mockMvc.perform(post("/api/reservations/simulate").with(admin())
						.contentType(MediaType.APPLICATION_JSON)
						.content("[" + String.join(",", bodies) + "]"))
				.andExpect(status().isOk());
	}

	private static String body(String roomNumber, String bookingReference, String arrival, String departure,
							   String status) {
		return """
				{"emailLabel": "%s", "roomNumber": "%s", "bookingReference": "%s",
				 "arrivalDate": "%s", "departureDate": "%s", "channel": "Airbnb", "status": "%s"}
				""".formatted(LOFT, roomNumber, bookingReference, arrival, departure, status);
	}
}
