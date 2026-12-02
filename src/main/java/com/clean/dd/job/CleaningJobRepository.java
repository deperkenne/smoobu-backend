package com.clean.dd.job;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CleaningJobRepository extends JpaRepository<CleaningJob, UUID> {

	Optional<CleaningJob> findByReservationId(Long reservationId);

	/** Ménage avec logement, propriétaire, réservation et agent chargés en une requête. */
	@Query("""
			select j from CleaningJob j
			join fetch j.property p
			join fetch p.owner
			join fetch j.reservation
			left join fetch j.assignedAgent
			where j.id = :id
			""")
	Optional<CleaningJob> findDetailedById(@Param("id") UUID id);

	/** Ménages de l'agent, entre deux dates de départ facultatives. */
	@Query("""
			select j from CleaningJob j
			join fetch j.property
			join fetch j.reservation
			join fetch j.assignedAgent a
			where a.id = :agentId
			  and (cast(:from as LocalDate) is null or j.scheduledDate >= :from)
			  and (cast(:to as LocalDate) is null or j.scheduledDate <= :to)
			order by j.scheduledDate, j.windowStart
			""")
	List<CleaningJob> findByAgentInPeriod(@Param("agentId") UUID agentId,
										  @Param("from") LocalDate from,
										  @Param("to") LocalDate to);

	/** Ménages d'un customer (null = tous), filtrés par jour de départ et statut facultatifs. */
	@Query("""
			select j from CleaningJob j
			join fetch j.property p
			join fetch p.owner o
			join fetch j.reservation
			left join fetch j.assignedAgent
			where (cast(:customerId as String) is null or o.customer.id = :customerId)
			  and (cast(:date as LocalDate) is null or j.scheduledDate = :date)
			  and (:status is null or j.status = :status)
			order by j.scheduledDate, j.windowStart
			""")
	List<CleaningJob> findForDispatch(@Param("customerId") String customerId,
									  @Param("date") LocalDate date,
									  @Param("status") JobStatus status);

	/** Ménages d'une chambre d'un logement, dans les statuts donnés. */
	@Query("""
			select j from CleaningJob j
			join j.reservation r
			where j.property.id = :propertyId and r.roomNumber = :roomNumber and j.status in :statuses
			""")
	List<CleaningJob> findByRoomAndStatusIn(@Param("propertyId") UUID propertyId,
											@Param("roomNumber") String roomNumber,
											@Param("statuses") Collection<JobStatus> statuses);
}
