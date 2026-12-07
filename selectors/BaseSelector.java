package com.oculix.framework.selectors;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.sikuli.script.Pattern;

/**
 * Base class for every {@code *Selectors} declaration in your test framework.
 * <p>
 * Subclass once per "scope" of your application (LoginPage, Checkout,
 * AdminPanel...) and declare your reference images as {@code public static final}
 * fields resolved through {@link #resolve(String)} or {@link #resolveAsPatterns(String, double)}.
 *
 * <h2>Folder layout</h2>
 * <p>Drop your reference PNGs anywhere under {@code BASE_DIR} — the recursive
 * walk resolves the full path by filename at class-load time, so renaming or
 * reorganizing subfolders never breaks the code.
 *
 * <h2>Versioning convention</h2>
 * <p>UI changes happen. The framework supports drop-in newer versions of an
 * icon without losing the previous ones. The convention is naming-based:
 *
 * <pre>
 *   login_button.png            ← current version
 *   login_button_v2.png         ← variant (suffix _v2, _v3, ...)
 *   login_button_legacy.png     ← previous version kept as fallback
 *   login_button_dark.png       ← thematic variant (dark theme)
 * </pre>
 *
 * <p>{@link #resolveAsPatterns(String, double)} returns a {@code Pattern[]}
 * with every variant, sorted by file modification time (most recent first).
 * Hand it straight to {@code Region.findAny(patterns)} — SikuliX/OculiX tries
 * each variant in order and returns the first match on screen. Result:
 * dropping a fresh capture into the folder is enough to upgrade your test,
 * and the legacy image stays as automatic fallback if the new UI variant
 * isn't shown on the current screen.
 *
 * <h2>Configuration</h2>
 * <p>{@code BASE_DIR} defaults to {@code $PWD/screens/} and is overridable
 * via the JVM property {@code -Doculix.screens.dir=/path/to/screens}.
 */
public abstract class BaseSelector {

	/**
	 * Root folder where reference PNGs live. Override with:
	 * <pre>java -Doculix.screens.dir=/abs/path ...</pre>
	 */
	protected static final String BASE_DIR = System.getProperty(
			"oculix.screens.dir",
			System.getProperty("user.dir") + File.separator + "screens"
	);

	/**
	 * Recursively walks {@link #BASE_DIR} and returns the absolute path of the
	 * first file whose name equals {@code filename}, or {@code null} if absent.
	 * <p>
	 * Returning {@code null} at class-load time lets you preflight-check —
	 * any field holding {@code null} flags a missing reference image, which
	 * you can fail fast on at test setup instead of catching an obscure
	 * {@code FindFailed} mid-scenario.
	 */
	protected static String resolve(String filename) {
		Path base = Paths.get(BASE_DIR);
		if (!Files.isDirectory(base)) {
			System.err.println("[selectors] BASE_DIR is not a directory: " + base);
			return null;
		}
		try (Stream<Path> files = Files.walk(base)) {
			return files
					.filter(Files::isRegularFile)
					.filter(p -> p.getFileName().toString().equals(filename))
					.findFirst()
					.map(Path::toString)
					.orElse(null);
		} catch (IOException e) {
			System.err.println("[selectors] error walking " + base + ": " + e.getMessage());
			return null;
		}
	}

	/**
	 * Returns every variant of {@code baseName}, sorted most-recent-first by
	 * file modification time. Variant matching uses the naming convention
	 * documented at the class level:
	 *
	 * <pre>baseName="login_button" matches:
	 *   login_button.png
	 *   login_button_v2.png
	 *   login_button_legacy.png
	 *   login_button_dark.png</pre>
	 *
	 * Empty list if none found. Output paths are absolute filesystem paths.
	 */
	protected static List<String> resolveAllVariants(String baseName) {
		Path base = Paths.get(BASE_DIR);
		if (!Files.isDirectory(base)) {
			return List.of();
		}
		try (Stream<Path> files = Files.walk(base)) {
			return files
					.filter(Files::isRegularFile)
					.filter(p -> matchesVariant(p.getFileName().toString(), baseName))
					.sorted(Comparator.comparingLong(BaseSelector::lastModified).reversed())
					.map(Path::toString)
					.collect(Collectors.toList());
		} catch (IOException e) {
			System.err.println("[selectors] error scanning variants of " + baseName + ": " + e.getMessage());
			return List.of();
		}
	}

	/**
	 * Builds a SikuliX-ready {@code Pattern[]} for every variant of
	 * {@code baseName}, ordered most-recent-first, each pre-configured with
	 * {@code similarity}. Hand the array to {@code Region.findAny(patterns)}
	 * or iterate manually if you need per-variant logic.
	 *
	 * @param baseName   e.g. {@code "login_button"} (no extension, no suffix)
	 * @param similarity SikuliX similarity threshold (0.0 to 1.0, e.g. 0.85)
	 * @return Pattern array, never null. Empty if no variant exists on disk.
	 */
	protected static Pattern[] resolveAsPatterns(String baseName, double similarity) {
		List<String> paths = resolveAllVariants(baseName);
		return paths.stream()
				.map(p -> new Pattern(p).similar(similarity))
				.toArray(Pattern[]::new);
	}

	// ─── internals ───────────────────────────────────────────────────────────

	private static boolean matchesVariant(String filename, String baseName) {
		// Accept: "<baseName>.png", "<baseName>_<variant>.png" (any extension).
		int dot = filename.lastIndexOf('.');
		if (dot < 0) return false;
		String stem = filename.substring(0, dot);
		return stem.equals(baseName) || stem.startsWith(baseName + "_");
	}

	private static long lastModified(Path p) {
		try {
			return Files.getLastModifiedTime(p).toMillis();
		} catch (IOException e) {
			return 0L;
		}
	}
}
