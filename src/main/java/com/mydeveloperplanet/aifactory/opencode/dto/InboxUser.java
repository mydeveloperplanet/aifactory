package com.mydeveloperplanet.aifactory.opencode.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Session.Inbox.User response from POST /api/session/{id}/prompt. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record InboxUser(String id, String sessionID, String type, String delivery) {
}
