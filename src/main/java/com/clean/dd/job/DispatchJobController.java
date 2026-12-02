package com.clean.dd.job;

import com.clean.dd.job.dto.CleaningJobResponse;
import com.clean.dd.job.dto.ReassignJobRequest;
import com.clean.dd.shared.security.Caller;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Planning des ménages. CUSTOMER : ménages de ses logements ; ADMIN : tous. */
@RestController
@RequestMapping("/api/jobs")
@PreAuthorize("hasAnyRole('CUSTOMER', 'ADMIN')")
public class DispatchJobController {

	private final JobQueryService jobQueryService;
	private final JobCommandService jobCommandService;

	public DispatchJobController(JobQueryService jobQueryService, JobCommandService jobCommandService) {
		this.jobQueryService = jobQueryService;
		this.jobCommandService = jobCommandService;
	}

	@GetMapping
	public List<CleaningJobResponse> list(
			JwtAuthenticationToken authentication,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
			@RequestParam(required = false) JobStatus status) {
		return jobQueryService.listForDispatch(Caller.of(authentication), date, status);
	}

	/** Ménages confiés à un agent du customer (ADMIN : de n'importe quel customer), entre deux dates facultatives. */
	@GetMapping("/agents/{agentId}")
	public List<CleaningJobResponse> listOfAgent(
			JwtAuthenticationToken authentication,
			@PathVariable UUID agentId,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
		return jobQueryService.listOfAgent(Caller.of(authentication), agentId, from, to);
	}

	/** Confie le ménage à un autre agent (ou le repropose au même après un refus). */
	@PostMapping("/{id}/reassign")
	public CleaningJobResponse reassign(JwtAuthenticationToken authentication, @PathVariable UUID id,
										@Valid @RequestBody ReassignJobRequest request) {
		return jobCommandService.reassign(Caller.of(authentication), id, request.agentId());
	}
}
