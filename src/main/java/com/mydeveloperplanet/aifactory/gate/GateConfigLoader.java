package com.mydeveloperplanet.aifactory.gate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.mydeveloperplanet.aifactory.config.FactoryProperties;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.stereotype.Component;

/**
 * Loads {@code .factory.yml} from a target repository. The file is intentionally flat
 * and unknown keys are rejected: a typo such as {@code gates:} must not silently turn
 * the gate off.
 */
@Component
public class GateConfigLoader {

	private static final List<String> FILE_NAMES = List.of(".factory.yml", ".factory.yaml");

	private static final Set<String> KEYS = Set.of("gate", "setup", "timeout");

	private final FactoryProperties properties;

	public GateConfigLoader(FactoryProperties properties) {
		this.properties = properties;
	}

	public Optional<Path> configFile(Path repositoryRoot) {
		for (String name : FILE_NAMES) {
			Path candidate = repositoryRoot.resolve(name);
			if (Files.isRegularFile(candidate)) {
				return Optional.of(candidate);
			}
		}
		return Optional.empty();
	}

	public GateConfig load(Path repositoryRoot) {
		Optional<Path> file = configFile(repositoryRoot);
		if (file.isEmpty()) {
			return GateConfig.absent(properties.gateTimeout());
		}
		return loadFile(file.get());
	}

	private GateConfig loadFile(Path file) {
		try {
			List<PropertySource<?>> sources = new YamlPropertySourceLoader()
				.load("factory-config", new FileSystemResource(file));
			if (sources.isEmpty()) {
				return GateConfig.absent(properties.gateTimeout());
			}
			PropertySource<?> source = sources.getLast();
			rejectUnknownKeys(source);
			String gate = stringValue(source, "gate");
			String setup = stringValue(source, "setup");
			Duration timeout = timeout(source, properties.gateTimeout());
			return new GateConfig(Optional.ofNullable(gate), Optional.ofNullable(setup), timeout);
		}
		catch (GateConfigException ex) {
			throw ex;
		}
		catch (IOException | RuntimeException ex) {
			throw new GateConfigException("invalid " + file.getFileName() + ": " + ex.getMessage(), ex);
		}
	}

	private static void rejectUnknownKeys(PropertySource<?> source) {
		if (!(source instanceof EnumerablePropertySource<?> enumerable)) {
			return;
		}
		for (String name : enumerable.getPropertyNames()) {
			String topLevel = topLevelKey(name);
			if (!KEYS.contains(topLevel)) {
				throw new GateConfigException("unknown key '" + topLevel
						+ "' in .factory.yml (allowed: gate, setup, timeout)");
			}
			if (!topLevel.equals(name)) {
				throw new GateConfigException("'" + topLevel + "' must be a string, got a nested value");
			}
		}
	}

	private static String topLevelKey(String name) {
		int dot = name.indexOf('.');
		int bracket = name.indexOf('[');
		int end;
		if (dot < 0) {
			end = bracket;
		}
		else if (bracket < 0) {
			end = dot;
		}
		else {
			end = Math.min(dot, bracket);
		}
		return (end < 0) ? name : name.substring(0, end);
	}

	private static String stringValue(PropertySource<?> source, String key) {
		Object value = source.getProperty(key);
		if (value == null) {
			return null;
		}
		if (!(value instanceof String text)) {
			throw new GateConfigException("'" + key + "' must be a string, got "
					+ value.getClass().getSimpleName());
		}
		String stripped = text.strip();
		if (stripped.isEmpty()) {
			throw new GateConfigException("'" + key + "' must not be blank");
		}
		return stripped;
	}

	private static Duration timeout(PropertySource<?> source, Duration fallback) {
		Object value = source.getProperty("timeout");
		if (value == null) {
			return fallback;
		}
		String text = String.valueOf(value).strip();
		if (text.isEmpty()) {
			throw new GateConfigException("'timeout' must not be blank");
		}
		// A bare number would parse as milliseconds (900 -> 900ms), which would kill a
		// real gate almost instantly. Demand an explicit unit instead of guessing.
		if (text.matches("\\d+")) {
			throw new GateConfigException("'timeout' must include a unit (e.g. 900s, 15m, PT15M), got '"
					+ text + "'");
		}
		try {
			Duration timeout = DurationStyle.detectAndParse(text);
			if (timeout.isZero() || timeout.isNegative()) {
				throw new GateConfigException("'timeout' must be positive");
			}
			return timeout;
		}
		catch (IllegalArgumentException ex) {
			throw new GateConfigException("invalid 'timeout' value '" + text
					+ "' (use e.g. 900s, 15m, PT15M)", ex);
		}
	}

}
