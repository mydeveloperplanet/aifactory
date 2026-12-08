package com.mydeveloperplanet.aifactory.opencode.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Subset of Model.Info we need for validation. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ModelInfo(String id, String providerID, String name) {
}
