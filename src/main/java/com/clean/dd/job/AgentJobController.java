package com.clean.dd.job;

import com.clean.dd.job.dto.CleaningJobResponse;
import com.clean.dd.job.dto.DeclineJobRequest;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Ménages de l'agent connecté ; l'agent vient toujours du jeton. */
@RestController
@RequestMapping("/api/me/jobs")
@PreAuthorize("hasAnyRole('AGENT','CUSTOMER')")
public class AgentJobController {

	private final JobQueryService jobQueryService;
	private final JobCommandService jobCommandService;

	public AgentJobController(JobQueryService jobQueryService, JobCommandService jobCommandService) {
		this.jobQueryService = jobQueryService;
		this.jobCommandService = jobCommandService;
	}

	@GetMapping
	public List<CleaningJobResponse> list(
			@AuthenticationPrincipal Jwt jwt,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
		return jobQueryService.listMine(jwt, from, to);
	}

	@PostMapping("/{id}/accept")
	public CleaningJobResponse accept(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
		return jobCommandService.accept(jwt, id);
	}

	@PostMapping("/{id}/decline")
	public CleaningJobResponse decline(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
									   @Valid @RequestBody DeclineJobRequest request) {
		return jobCommandService.decline(jwt, id, request.reason());
	}

	@PostMapping("/{id}/start")
	public CleaningJobResponse start(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
		return jobCommandService.start(jwt, id);
	}

	@PostMapping("/{id}/complete")
	public CleaningJobResponse complete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
		return jobCommandService.complete(jwt, id);
	}
}
