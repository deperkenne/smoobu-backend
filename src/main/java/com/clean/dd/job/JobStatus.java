package com.clean.dd.job;

import java.util.Set;

/** Statut d'un ménage (machine à états du plan d'architecture). */
public enum JobStatus {
	PENDING,
	ACCEPTED,
	DECLINED,
	IN_PROGRESS,
	COMPLETED,
	CANCELED;

	/** Ménage pas encore commencé : il peut encore être replanifié ou annulé. */
	public static final Set<JobStatus> OPEN = Set.of(PENDING, ACCEPTED, DECLINED);

	public boolean isOpen() {
		return OPEN.contains(this);
	}
}
