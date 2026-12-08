package com.mydeveloperplanet.aifactory.opencode.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record PermissionReplyRequest(String decision, String message) {

	public static PermissionReplyRequest once() {
		return new PermissionReplyRequest("once", null);
	}

	public static PermissionReplyRequest always() {
		return new PermissionReplyRequest("always", null);
	}

	public static PermissionReplyRequest reject(String message) {
		return new PermissionReplyRequest("reject", message);
	}

}
