package com.mydeveloperplanet.aifactory.domain;

import java.nio.file.Path;
import java.util.Objects;

/**
 * A target git repository, resolved to its top-level directory.
 *
 * @param root the repository root, real path
 * @param head the full commit hash currently checked out
 * @param headSubject the subject line of {@code head}
 */
public record Repository(Path root, String head, String headSubject) {

	public Repository {
		Objects.requireNonNull(root, "root");
		Objects.requireNonNull(head, "head");
		Objects.requireNonNull(headSubject, "headSubject");
	}

	public String shortHead() {
		return (head.length() > 7) ? head.substring(0, 7) : head;
	}

}
