package com.clean.dd.job.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Motif du refus d'un ménage par l'agent. */
public record DeclineJobRequest(@NotBlank @Size(max = 500) String reason) {
}
