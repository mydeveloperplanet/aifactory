package com.mydeveloperplanet.aifactory.opencode.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record SessionInterruptResponse(boolean interrupted) {
}
