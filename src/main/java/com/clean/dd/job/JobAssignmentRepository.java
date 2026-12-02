package com.clean.dd.job;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface JobAssignmentRepository extends JpaRepository<JobAssignment, UUID> {

	List<JobAssignment> findByJobIdAndResponseIn(UUID jobId, Collection<AssignmentResponse> responses);

	/** Historique des propositions d'un ménage, la plus ancienne d'abord. */
	List<JobAssignment> findByJobIdOrderByAssignedAt(UUID jobId);
}
