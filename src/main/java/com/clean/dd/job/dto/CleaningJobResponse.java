package com.clean.dd.job.dto;

import com.clean.dd.job.CleaningJob;
import com.clean.dd.job.JobStatus;
import com.clean.dd.owner.Property;
import com.clean.dd.user.User;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record CleaningJobResponse(
		UUID id,
		JobStatus status,
		LocalDate scheduledDate,
		Instant windowStart,
		Instant windowEnd,
		UUID propertyId,
		String propertyName,
		String street,
		String postalCode,
		String city,
		Long reservationId,
		String bookingReference,
		String roomNumber,
		UUID agentId,
		String agentName,
		Instant startedAt,
		Instant completedAt) {

	public static CleaningJobResponse from(CleaningJob j) {
		Property p = j.getProperty();
		User agent = j.getAssignedAgent();
		return new CleaningJobResponse(j.getId(), j.getStatus(), j.getScheduledDate(), j.getWindowStart(),
				j.getWindowEnd(), p.getId(), p.getName(), p.getStreet(), p.getPostalCode(), p.getCity(),
				j.getReservation().getId(), j.getReservation().getBookingNumber(), j.getReservation().getRoomNumber(),
				agent == null ? null : agent.getId(), agent == null ? null : agent.getFullName(),
				j.getStartedAt(), j.getCompletedAt());
	}
}
