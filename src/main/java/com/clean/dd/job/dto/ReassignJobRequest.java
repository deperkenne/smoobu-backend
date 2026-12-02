package com.clean.dd.job.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/** Agent à qui confier le ménage ; il doit appartenir au même customer que le logement. */
public record ReassignJobRequest(@NotNull UUID agentId) {
}
