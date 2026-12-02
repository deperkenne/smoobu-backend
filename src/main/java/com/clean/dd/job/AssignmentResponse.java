package com.clean.dd.job;

import java.util.Set;

/** Réponse d'un agent à la proposition d'un ménage. */
public enum AssignmentResponse {
	PENDING,
	ACCEPTED,
	DECLINED,
	/** Proposition retirée (ménage annulé ou confié à un autre agent). */
	REVOKED;

	/** Proposition encore en cours : l'agent n'a pas répondu ou a accepté. */
	public static final Set<AssignmentResponse> CURRENT = Set.of(PENDING, ACCEPTED);
}
