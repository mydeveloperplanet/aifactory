package com.mydeveloperplanet.aifactory.opencode.dto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Envelope for {@code GET /api/session/{id}/context}. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ContextEnvelope(List<SessionMessage> data) {
}
