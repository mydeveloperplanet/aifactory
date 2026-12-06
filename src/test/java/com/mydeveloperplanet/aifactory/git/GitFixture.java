package com.mydeveloperplanet.aifactory.git;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Test-only repository fixture. It initialises an isolated repo with deterministic
 * identity and no user hooks, so the factory's git tests do not depend on the
 * developer's global git configuration.
 */
public final class GitFixture {

	private final Git git = new Git();

	private final Path root;

	private GitFixture(Path root) {
		this.root = root;
	}

	public static GitFixture create(Path parent, String name) throws IOException {
		Path root = parent.resolve(name);
		Files.createDirectories(root);
		GitFixture fixture = new GitFixture(root);
		fixture.git.checked(root, "init", "-b", "main");
		Path hooks = root.resolve(".git/empty-hooks");
		Files.createDirectories(hooks);
		fixture.git.checked(root, "config", "core.hooksPath", hooks.toString());
		fixture.git.checked(root, "config", "user.email", "factory@example.com");
		fixture.git.checked(root, "config", "user.name", "Factory Test");
		fixture.git.checked(root, "config", "commit.gpgsign", "false");
		fixture.git.checked(root, "config", "tag.gpgsign", "false");
		Files.writeString(root.resolve("README.md"), "# test\n");
		fixture.git.checked(root, "add", "--all");
		fixture.git.checked(root, "commit", "-m", "initial");
		return fixture;
	}

	public Path root() {
		return this.root;
	}

	public String git(String... arguments) {
		return this.git.checked(this.root, arguments);
	}

	Git.Result run(String... arguments) {
		return this.git.run(this.root, arguments);
	}

	public void write(String relativePath, String content) throws IOException {
		Path file = this.root.resolve(relativePath);
		Files.createDirectories(file.getParent());
		Files.writeString(file, content);
	}

}
