package com.mydeveloperplanet.aifactory.opencode;

import java.nio.file.Path;

import com.mydeveloperplanet.aifactory.opencode.dto.PermissionRequest;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PermissionPolicyTest {

	@Test
	void allowsResourcesInsideWorktree() {
		Path root = Path.of("/tmp/repo.factory-abc123").toAbsolutePath();
		PermissionPolicy policy = new PermissionPolicy(root);

		PermissionPolicy.Result result = policy.evaluate(new PermissionRequest("per_1", "ses_1", "file.read",
				java.util.List.of(root.resolve("src/Main.java").toString()), java.util.List.of(), java.util.Map.of(),
				null));

		assertThat(result.decision()).isEqualTo(PermissionPolicy.Decision.ALLOW_ALWAYS);
	}

	@Test
	void allowsRelativeResources() {
		Path root = Path.of("/tmp/repo.factory-abc123").toAbsolutePath();
		PermissionPolicy policy = new PermissionPolicy(root);

		PermissionPolicy.Result result = policy.evaluate(new PermissionRequest("per_1", "ses_1", "file.read",
				java.util.List.of("src/Main.java"), java.util.List.of(), java.util.Map.of(), null));

		assertThat(result.decision()).isEqualTo(PermissionPolicy.Decision.ALLOW_ALWAYS);
	}

	@Test
	void deniesResourcesOutsideWorktree() {
		Path root = Path.of("/tmp/repo.factory-abc123").toAbsolutePath();
		PermissionPolicy policy = new PermissionPolicy(root);

		PermissionPolicy.Result result = policy.evaluate(new PermissionRequest("per_1", "ses_1", "file.read",
				java.util.List.of("/home/user/.ssh/id_rsa"), java.util.List.of(), java.util.Map.of(), null));

		assertThat(result.decision()).isEqualTo(PermissionPolicy.Decision.DENY);
		assertThat(result.reason()).contains("outside worktree");
	}

	@Test
	void deniesWhenAnyResourceEscapes() {
		Path root = Path.of("/tmp/repo.factory-abc123").toAbsolutePath();
		PermissionPolicy policy = new PermissionPolicy(root);

		PermissionPolicy.Result result = policy.evaluate(new PermissionRequest("per_1", "ses_1", "shell",
				java.util.List.of(root.resolve("pom.xml").toString(), "/etc/passwd"), java.util.List.of(),
				java.util.Map.of(), null));

		assertThat(result.decision()).isEqualTo(PermissionPolicy.Decision.DENY);
	}

	@Test
	void deniesEmptyResources() {
		Path root = Path.of("/tmp/repo.factory-abc123").toAbsolutePath();
		PermissionPolicy policy = new PermissionPolicy(root);

		PermissionPolicy.Result result = policy.evaluate(new PermissionRequest("per_1", "ses_1", "shell",
				java.util.List.of(), java.util.List.of(), java.util.Map.of(), null));

		assertThat(result.decision()).isEqualTo(PermissionPolicy.Decision.DENY);
	}

}
