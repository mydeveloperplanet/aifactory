package com.mydeveloperplanet.aifactory.opencode;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class XdgEnvironmentTest {

	private static final Path HOME = Path.of("/home/dev");

	private static final Path XDG = Path.of("/work/repo/.factory/xdg");

	@Test
	void pathsInsideTheRunXdgRootAreFine() {
		String paths = """
				data: /work/repo/.factory/xdg/data/opencode
				state: /work/repo/.factory/xdg/state/opencode
				cache: /work/repo/.factory/xdg/cache/opencode
				""";

		assertThat(XdgEnvironment.escapesHome(XDG, HOME, paths)).isFalse();
	}

	@Test
	void aPathUnderHomeOutsideTheRunIsADeviation() {
		String paths = """
				data: /work/repo/.factory/xdg/data/opencode
				state: /home/dev/.local/share/opencode
				cache: /work/repo/.factory/xdg/cache/opencode
				""";

		assertThat(XdgEnvironment.escapesHome(XDG, HOME, paths)).isTrue();
	}

	@Test
	void blankOutputIsNotADeviation() {
		assertThat(XdgEnvironment.escapesHome(XDG, HOME, null)).isFalse();
		assertThat(XdgEnvironment.escapesHome(XDG, HOME, "   \n")).isFalse();
	}

	@Test
	void relativeOrInformationalLinesAreIgnored() {
		String paths = """
				config: /work/repo/.factory/xdg/config/opencode
				help: see the docs
				""";

		assertThat(XdgEnvironment.escapesHome(XDG, HOME, paths)).isFalse();
	}

}
