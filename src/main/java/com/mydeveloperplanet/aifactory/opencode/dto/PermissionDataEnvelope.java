package com.mydeveloperplanet.aifactory.opencode.dto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record PermissionDataEnvelope(List<PermissionRequest> data) {
}
