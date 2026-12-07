package com.oculix.framework.managers;

import org.sikuli.script.*;
import org.sikuli.vnc.VNCScreen;
import org.sikuli.basics.Settings;
import javax.swing.*;
import java.awt.*;
import java.awt.Font;
import java.awt.Rectangle;
import java.io.File;
import java.io.PrintStream;
import java.nio.file.Paths;
import java.text.Normalizer;
import java.text.SimpleDateFormat;
import java.time.Duration;
import java.util.*;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.slf4j.MarkerFactory;





/**
 * <h1>ScreenOperationsManager &mdash; visual automation orchestrator</h1>
 *
 * <p>Drives legacy and modern GUIs through image recognition and OCR. Works
 * transparently against a local {@link Screen} or against a {@link VNCScreen}
 * for headless / remote runs &mdash; every operation targets the right screen
 * automatically via {@link #activeRegion()}.</p>
 *
 * <p>Built on top of OculiX (the SikuliX continuation), this manager composes
 * specialised sub-managers ({@link ClickManager}, {@link TypeManager},
 * {@link WaitManager}, {@link OCRManager}, {@link RegionManager},
 * {@link CaptureManager}) and adds the pieces that real-world parallel runs
 * need: a dynamic VNC port allocator (because two test suites once read each
 * other's screen and it took a while to figure out why), and an OCR-driven
 * grid navigator ({@link #clickOnInputByRowAndColumn}) for tables whose
 * dimensions change with language, resolution, and middleware mood.</p>
 *
 * <h2>Architecture</h2>
 * <ul>
 *   <li>Extends {@link ScreenOperationsConfig} for SikuliX init and perf settings.</li>
 *   <li>Composition over inheritance: each concern is delegated to a dedicated manager.</li>
 *   <li>Pluggable OCR backend &mdash; Tesseract (via OculiX) by default,
 *       PaddleOCR HTTP backend as opt-in.</li>
 *   <li>No reliance on Windows focus &mdash; zero pollution between parallel instances.</li>
 * </ul>
 *
 * @author Julien Mer
 * @version 3.0
 * @see ScreenOperationsConfig
 * @see ClickManager
 * @see TypeManager
 * @see WaitManager
 * @see OCRManager
 * @see RegionManager
 * @see CaptureManager
 */

public class ScreenOperationsManager extends ScreenOperationsConfig {

	/**
	 * SLF4J logger for the framework. Backs {@link FrameworkLog} (and the
	 * deprecated {@link KeywordUtil} shim) so every emitted line is routed
	 * through the standard Logback pipeline configured in
	 * {@code src/main/resources/logback.xml}.
	 */
	private static final Logger LOGGER = LoggerFactory.getLogger(ScreenOperationsManager.class);

	// Per-thread cache for OCR-detected text coordinates — keeps a
	// per-test isolation when running scenarios in parallel.
	private static ThreadLocal<Map<String, int[]>> textCoordinatesCache = ThreadLocal.withInitial(HashMap::new);

	/**
	 * Registry of post-click delays keyed by upper-case button name.
	 *
	 * <p>Backs {@link #postClickDelay(String)} and is mutated through
	 * {@link #registerPostClickDelay(String, Duration)}. The map is a
	 * {@link ConcurrentHashMap} so callers can register custom delays from any
	 * thread, including while another thread is reading a delay. Built-in
	 * defaults are seeded in the static initialiser below and reflect the values
	 * the previous hard-coded {@code switch} used.</p>
	 *
	 * <p>Keys are stored upper-cased to keep the lookup case-insensitive, matching
	 * the previous behaviour of {@code postClickDelay}.</p>
	 */
	private static final Map<String, Duration> POST_CLICK_DELAYS = new ConcurrentHashMap<>();

	static {
		// Built-in defaults — values are copied verbatim from the original switch
		// in postClickDelay (TOGGLE PRESCAN / CONFIRM / VALIDATE). The legacy
		// "contains POPUP" fallback is still honoured inside postClickDelay
		// itself, so it does not need a dedicated map key here.
		POST_CLICK_DELAYS.put("TOGGLE PRESCAN", Duration.ofMillis(1000));
		POST_CLICK_DELAYS.put("CONFIRM",        Duration.ofMillis(1200));
		POST_CLICK_DELAYS.put("VALIDATE",       Duration.ofMillis(800));
	}

	// OCR configuration (tessdata path, language, PSM, OEM, whitelist) is now
	// handled natively by OculiX via OCR.globalOptions() — see the OculiX
	// docs. The framework no longer ships its own OCRWrapper.

	// ═══════════════════════════════════════════════════════════════════════
	// MANAGERS - composition via delegation
	// ═══════════════════════════════════════════════════════════════════════
	private final ClickManager clickManager;
	private final TypeManager typeManager;
	private final WaitManager waitManager;
	private final OCRManager ocrManager;
	private final RegionManager regionManager;
	private final CaptureManager captureManager;

	/**
	 * Creates a façade backed by a local {@link Screen}.
	 *
	 * <p>Delegates to {@link ScreenOperationsConfig#ScreenOperationsConfig()} for
	 * the SikuliX init and {@code Settings} tuning, then wires the six specialised
	 * managers ({@link ClickManager}, {@link TypeManager}, {@link WaitManager},
	 * {@link OCRManager}, {@link RegionManager}, {@link CaptureManager}) over the
	 * inherited {@code screenHolder}.</p>
	 */
	public ScreenOperationsManager() {
		super();  // ScreenOperationsConfig() inits screen + Settings
		typeManager = new TypeManager(screenHolder);
		clickManager = new ClickManager(screenHolder, highlightDelay, typeManager);
		ocrManager = new OCRManager(screenHolder);
		waitManager = new WaitManager(screenHolder, highlightDelay, clickManager);
		regionManager = new RegionManager(screenHolder, highlightDelay, waitManager, ocrManager);
		captureManager = new CaptureManager(screenHolder);
	}
	/**
	 * Creates a façade backed by a {@link VNCScreen} connected to the given host.
	 *
	 * <p>Used for headless / remote runs. Delegates to
	 * {@link ScreenOperationsConfig#ScreenOperationsConfig(String, int, int, int)}
	 * for the VNC handshake, then wires the six specialised managers.</p>
	 *
	 * @param host        VNC server host name or IP address
	 * @param port        VNC server port
	 * @param connTimeout connection timeout in seconds
	 * @param timeout     read timeout in seconds
	 */
	public ScreenOperationsManager(String host, int port, int connTimeout, int timeout) {
		super(host, port, connTimeout, timeout);
	    initSteps();
		typeManager = new TypeManager(screenHolder);
		clickManager = new ClickManager(screenHolder, highlightDelay, typeManager);
		ocrManager = new OCRManager(screenHolder);
		waitManager = new WaitManager(screenHolder, highlightDelay, clickManager);
		regionManager = new RegionManager(screenHolder, highlightDelay, waitManager, ocrManager);
		captureManager = new CaptureManager(screenHolder);
	}

	// ═══════════════════════════════════════════════════════════════════════
	// INTERNAL ACCESSORS - package-private helpers used by managers
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Returns the project directory for managers that need it.
	 */
	static String getProjectDir() {
		return RunConfiguration.getProjectDir();
	}

	/**
	 * Returns the reports folder for managers that need it.
	 */
	static String getReportFolder() {
		return RunConfiguration.getReportFolder();
	}

	/**
	 * Executes an action with logs temporarily silenced.
	 *
	 * @param action the action to run
	 */
	protected void executeWithSilencedLogs(Runnable action) {
		PrintStream originalOut = System.out;
		try {
			System.setOut(new PrintStream(new NullOutputStream()));
			action.run();
		} finally {
			System.setOut(originalOut);
		}
	}

	private static class NullOutputStream extends java.io.OutputStream {
		@Override
		public void write(int b) {
			// no-op
		}
	}

	/**
	 * Structured logger for framework Managers, built on SLF4J Markers.
	 *
	 * <p>Each helper tags a log event with a {@link Marker} that identifies the
	 * framework-level semantic ({@code INFO} / {@code PASS} / {@code WARN} /
	 * {@code ERROR} / {@code FAIL}) and routes it through the standard SLF4J
	 * level that best matches its severity. Timestamp, thread name and marker
	 * are rendered by the Logback pattern declared in {@code logback.xml}
	 * &mdash; the framework no longer formats anything by hand.</p>
	 *
	 * <p>{@link #markFailedAndStop(String)} additionally throws an
	 * {@link AssertionError} so callers can use it to abort the current
	 * scenario deterministically; harnesses are expected to catch the error
	 * at their boundary.</p>
	 */
	public static final class FrameworkLog {

		/** Marker tagging informational scenario lines. Routed via SLF4J {@code INFO}. */
		public static final Marker INFO_M  = MarkerFactory.getMarker("INFO");

		/** Marker tagging successful checkpoints. Routed via SLF4J {@code INFO}. */
		public static final Marker PASS_M  = MarkerFactory.getMarker("PASS");

		/** Marker tagging non-fatal anomalies. Routed via SLF4J {@code WARN}. */
		public static final Marker WARN_M  = MarkerFactory.getMarker("WARN");

		/** Marker tagging non-aborting errors. Routed via SLF4J {@code ERROR}. */
		public static final Marker ERROR_M = MarkerFactory.getMarker("ERROR");

		/** Marker tagging step failures (with or without abort). Routed via SLF4J {@code ERROR}. */
		public static final Marker FAIL_M  = MarkerFactory.getMarker("FAIL");

		private FrameworkLog() {
			// utility class — no instances
		}

		/**
		 * Logs an informational scenario line.
		 *
		 * <p>Tagged with {@link #INFO_M} and routed through SLF4J
		 * {@code INFO}.</p>
		 *
		 * @param message the string to log
		 */
		public static void logInfo(String message) {
			LOGGER.info(INFO_M, message);
		}

		/**
		 * Logs a scenario success checkpoint.
		 *
		 * <p>Tagged with {@link #PASS_M} and routed through SLF4J
		 * {@code INFO}.</p>
		 *
		 * @param message the success message
		 */
		public static void markPassed(String message) {
			LOGGER.info(PASS_M, message);
		}

		/**
		 * Logs a non-fatal anomaly such as a missing optional sprite.
		 *
		 * <p>Tagged with {@link #WARN_M} and routed through SLF4J
		 * {@code WARN}.</p>
		 *
		 * @param message the warning message
		 */
		public static void markWarning(String message) {
			LOGGER.warn(WARN_M, message);
		}

		/**
		 * Logs a non-aborting error (typically before a fallback attempt).
		 *
		 * <p>Tagged with {@link #ERROR_M} and routed through SLF4J
		 * {@code ERROR}.</p>
		 *
		 * @param message the error message
		 */
		public static void markError(String message) {
			LOGGER.error(ERROR_M, message);
		}

		/**
		 * Logs a step failure without aborting the scenario.
		 *
		 * <p>Tagged with {@link #FAIL_M} and routed through SLF4J
		 * {@code ERROR}. Use {@link #markFailedAndStop(String)} for the
		 * aborting variant.</p>
		 *
		 * @param message the failure message
		 */
		public static void markFailed(String message) {
			LOGGER.error(FAIL_M, message);
		}

		/**
		 * Logs a step failure and aborts the current scenario.
		 *
		 * <p>Tagged with {@link #FAIL_M}, routed through SLF4J {@code ERROR},
		 * then propagates an {@link AssertionError} carrying the same
		 * message. Callers can catch the error at the harness boundary.</p>
		 *
		 * @param message the failure message, also embedded in the thrown error
		 * @throws AssertionError on every call
		 */
		public static void markFailedAndStop(String message) {
			LOGGER.error(FAIL_M, message);
			throw new AssertionError(message);
		}
	}

	/**
	 * Legacy alias for {@link FrameworkLog}.
	 *
	 * <p>Kept for source compatibility with code written against the original
	 * keyword-style helper. Every method is a thin delegate to its
	 * {@link FrameworkLog} counterpart.</p>
	 *
	 * @deprecated use {@link FrameworkLog} instead. Will be removed in 4.0.
	 */
	@Deprecated
	public static class KeywordUtil {

		/**
		 * Delegates to {@link FrameworkLog#logInfo(String)}.
		 *
		 * @param message the string to log
		 */
		public static void logInfo(String message)     { FrameworkLog.logInfo(message); }

		/**
		 * Delegates to {@link FrameworkLog#markPassed(String)}.
		 *
		 * @param message the success message
		 */
		public static void markPassed(String message)  { FrameworkLog.markPassed(message); }

		/**
		 * Delegates to {@link FrameworkLog#markWarning(String)}.
		 *
		 * @param message the warning message
		 */
		public static void markWarning(String message) { FrameworkLog.markWarning(message); }

		/**
		 * Delegates to {@link FrameworkLog#markError(String)}.
		 *
		 * @param message the error message
		 */
		public static void markError(String message)   { FrameworkLog.markError(message); }

		/**
		 * Delegates to {@link FrameworkLog#markFailed(String)}.
		 *
		 * @param message the failure message
		 */
		public static void markFailed(String message)  { FrameworkLog.markFailed(message); }

		/**
		 * Delegates to {@link FrameworkLog#markFailedAndStop(String)}.
		 *
		 * @param message the failure message, also embedded in the thrown error
		 * @throws AssertionError on every call
		 */
		public static void markFailedAndStop(String message) { FrameworkLog.markFailedAndStop(message); }
	}

	// ═══════════════════════════════════════════════════════════════════════
	// UTILITY METHODS - kept on ScreenOperationsManager
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Sleeps for a button-specific delay after a click, so the next action does not
	 * race the UI.
	 *
	 * <p>Delays are resolved from the {@link #POST_CLICK_DELAYS} registry using the
	 * upper-cased {@code buttonName} as the lookup key, which keeps matching
	 * case-insensitive. Built-in defaults are seeded at class load
	 * ({@code "TOGGLE PRESCAN"} = 1000&nbsp;ms, {@code "CONFIRM"} = 1200&nbsp;ms,
	 * {@code "VALIDATE"} = 800&nbsp;ms). Callers can override these or add their
	 * own button names via
	 * {@link #registerPostClickDelay(String, Duration)} without recompiling.</p>
	 *
	 * <p>For source compatibility with previous releases, any button name whose
	 * upper-cased form contains {@code "POPUP"} falls back to a 500&nbsp;ms delay
	 * when no explicit entry is registered for it. Names that match neither the
	 * registry nor the popup fallback are treated as zero-delay.</p>
	 *
	 * <p>If the sleep is interrupted, the thread's interrupt flag is restored
	 * and the method returns &mdash; it does not throw.</p>
	 *
	 * @param buttonName the name of the button just clicked, matched case-insensitively
	 *                   against the {@link #POST_CLICK_DELAYS} registry
	 * @see #registerPostClickDelay(String, Duration)
	 */
	public static void postClickDelay(String buttonName) {
		String name = buttonName.toUpperCase();
		Duration d = POST_CLICK_DELAYS.get(name);
		if (d == null && name.contains("POPUP")) {
			// Preserved fallback from the original switch: any button name
			// containing "POPUP" gets a 500 ms wait when no explicit entry exists.
			d = Duration.ofMillis(500);
		}
		if (d == null) {
			d = Duration.ZERO;
		}
		long millis = d.toMillis();
		if (millis > 0) {
			try {
				Thread.sleep(millis);
				System.out.println("[INFO] Post-click delay applied for '" + buttonName + "': " + millis + "ms");
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
	}

	/**
	 * Registers a custom post-click delay for a button name. Overrides any
	 * built-in default. Thread-safe.
	 *
	 * <p>The {@code buttonName} is stored upper-cased so subsequent lookups from
	 * {@link #postClickDelay(String)} match case-insensitively, mirroring how the
	 * built-in defaults are seeded.</p>
	 *
	 * @param buttonName the button identifier passed to {@link #postClickDelay(String)};
	 *                   must not be {@code null}
	 * @param delay      the delay to wait after a click on this button; must
	 *                   not be {@code null}
	 * @throws NullPointerException if {@code buttonName} or {@code delay} is {@code null}
	 * @see #postClickDelay(String)
	 */
	public static void registerPostClickDelay(String buttonName, Duration delay) {
		Objects.requireNonNull(buttonName, "buttonName");
		Objects.requireNonNull(delay,      "delay");
		POST_CLICK_DELAYS.put(buttonName.toUpperCase(), delay);
	}

	/**
	 * Normalises a string for OCR comparison: strips diacritics, lowercases, and
	 * drops every character outside {@code [a-z0-9]}.
	 *
	 * <p>Built on {@link java.text.Normalizer.Form#NFD}. The regex strips spaces
	 * and punctuation too, which makes OCR comparisons survive transliteration and
	 * spacing drift &mdash; but it also means you cannot use it on strings where
	 * punctuation matters.</p>
	 *
	 * @param text the raw string to normalise
	 * @return the normalised string (alphanumeric ASCII, lowercase)
	 */
	public static String normalizeText(String text) {
		return Normalizer.normalize(text, Normalizer.Form.NFD)
				.replaceAll("[\\p{InCombiningDiacriticalMarks}]", "")
				.toLowerCase()
				.replaceAll("[^a-z0-9]", ""); // strips spaces and stray punctuation too
	}

	/**
	 * Clears the per-thread OCR coordinate cache used by
	 * {@link #clickOnInputByRowAndColumn(String, String, String)} and friends.
	 *
	 * <p>Call between scenarios when the screen has changed enough that the cached
	 * coordinates are stale. The cache is a {@code ThreadLocal} &mdash; calling
	 * this from thread A does not clear thread B's cache.</p>
	 */
	public static void clearTextCache() {
	    textCoordinatesCache.get().clear();
	}

	/**
	 * Marks the current step as empty: logs a warning, logs a failure, then throws.
	 *
	 * <p>Used as the body of placeholder steps so the test fails loud the moment
	 * someone runs an unfinished scenario.</p>
	 *
	 * @param stepName name of the empty step, embedded in the message;
	 *                 {@code null} is allowed and renders as {@code "this step"}
	 * @throws AssertionError always &mdash; propagated from
	 *         {@link KeywordUtil#markFailedAndStop(String)}
	 */
	public void markStepAsEmpty(String stepName) {
		String msg = "Empty step: " + (stepName != null ? stepName : "this step") + " must be implemented.";
		KeywordUtil.markWarning(msg);
		KeywordUtil.markFailedAndStop(msg);
	}

	/**
	 * Sets {@link Settings#DelayBeforeMouseDown}, {@link Settings#DelayBeforeDrag}
	 * and {@link Settings#DelayBeforeDrop} to {@code 0.2} seconds.
	 *
	 * <p>Drops the OculiX default delays for drag-and-drop. The mutation is
	 * JVM-wide: it affects every thread until something resets the values.</p>
	 */
	public void setFastDragDelays() {
		Settings.DelayBeforeMouseDown = 0.2;
		Settings.DelayBeforeDrag = 0.2;
		Settings.DelayBeforeDrop = 0.2;
		logInfo("Fast drag/drop delays applied.");
	}

	// ═══════════════════════════════════════════════════════════════════════
	// DELEGATIONS - ClickManager
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Delegates to {@link ClickManager#clickOn(String)}.
	 *
	 * @param imagePath path to the PNG sprite, resolved against the project image bundle
	 */
	public void clickOn(String imagePath) {
		clickManager.clickOn(imagePath);
	}

	/**
	 * Delegates to {@link ClickManager#clickOn(String, double)}.
	 *
	 * @param imagePath  path to the PNG sprite
	 * @param similarity match threshold in the practical range {@code 0.7} (forgiving)
	 *                   to {@code 0.99} (pixel-strict)
	 */
	public void clickOn(String imagePath, double similarity) {
		clickManager.clickOn(imagePath, similarity);
	}

	/**
	 * Delegates to {@link ClickManager#doubleClickOn(String)}.
	 *
	 * @param imagePath path to the PNG sprite
	 */
	public void doubleClickOn(String imagePath) {
		clickManager.doubleClickOn(imagePath);
	}

	/**
	 * Delegates to {@link ClickManager#hoverOn(String)}.
	 *
	 * @param imagePath path to the PNG sprite to hover over
	 */
	public void hoverOn(String imagePath) {
		clickManager.hoverOn(imagePath);
	}

	/**
	 * Delegates to {@link ClickManager#clickTopRightOfImage()}.
	 *
	 * @return {@code true} if the corner click was dispatched, {@code false} otherwise
	 * @throws Exception propagated from the underlying region lookup
	 */
	public boolean clickTopRightOfImage() throws Exception {
		return clickManager.clickTopRightOfImage();
	}

	/**
	 * Delegates to {@link ClickManager#clickNearImage(String, double, int, String)}.
	 *
	 * @param imagePath  path to the anchor PNG sprite
	 * @param similarity match threshold for the anchor
	 * @param offset     pixel offset from the anchor
	 * @param direction  one of {@code "left"}, {@code "right"}, {@code "above"}, {@code "below"}
	 * @return {@code true} if the anchor was found and the offset click was dispatched, {@code false} otherwise
	 */
	public boolean clickNearImage(String imagePath, double similarity, int offset, String direction) {
		return clickManager.clickNearImage(imagePath, similarity, offset, direction);
	}

	/**
	 * Delegates to
	 * {@link ClickManager#clickAndTypeNearImage(String, String, double, int, String)}.
	 *
	 * @param imagePath  path to the anchor PNG
	 * @param text       string to type after the click
	 * @param similarity match threshold for the anchor
	 * @param offset     pixel offset from the anchor
	 * @param direction  one of {@code "left"}, {@code "right"}, {@code "above"}, {@code "below"}
	 * @return {@code true} on success, {@code false} if the anchor was not found
	 */
	public boolean clickAndTypeNearImage(String imagePath, String text, double similarity, int offset, String direction) {
		return clickManager.clickAndTypeNearImage(imagePath, text, similarity, offset, direction);
	}

	/**
	 * Static utility &mdash; clicks the geometric centre of the active region.
	 *
	 * <p>Reclaims focus on modal popups that lose keyboard focus to a stray click.
	 * Reads {@code screenHolder.get()} directly &mdash; does not route through
	 * {@link ClickManager}. Failures are logged but swallowed.</p>
	 *
	 * @throws Exception only if the underlying {@code Region.click} raises one
	 */
	public static void clickOnWindowCenter() throws Exception {
		try {
			Location center = screenHolder.get().getCenter();
			screenHolder.get().click(center);
			System.out.println("Clicked at screen center: " + center);
		} catch (Exception e) {
			System.out.println("Center click failed: " + e.getMessage());
		}
	}

	// ═══════════════════════════════════════════════════════════════════════
	// DELEGATIONS - TypeManager
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Delegates to {@link TypeManager#typeText(String)}.
	 *
	 * @param text the string to type at the current keyboard focus
	 */
	public void typeText(String text) {
		typeManager.typeText(text);
	}

	/**
	 * Delegates to {@link TypeManager#typeTextWithEnter(String)}.
	 *
	 * @param text the string to type before pressing {@code Enter}
	 */
	public void typeTextWithEnter(String text) {
		typeManager.typeTextWithEnter(text);
	}

	/**
	 * Delegates to {@link TypeManager#pasteText(String)}.
	 *
	 * @param text the string to put on the clipboard and paste
	 */
	public void pasteText(String text) {
		typeManager.pasteText(text);
	}

	/**
	 * Delegates to {@link TypeManager#insertText(String, String)}.
	 *
	 * @param imagePath path to the PNG sprite identifying the input field
	 * @param text      the string to type after clicking the field
	 */
	public void insertText(String imagePath, String text) {
		typeManager.insertText(imagePath, text);
	}

	// ═══════════════════════════════════════════════════════════════════════
	// DELEGATIONS - WaitManager
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Delegates to {@link WaitManager#waitForElement(String, int)}.
	 *
	 * @param imagePath path to the PNG sprite to poll for
	 * @param timeout   seconds to wait before giving up
	 * @return {@code true} if found in time, {@code false} if the timeout elapsed
	 */
	public boolean waitForElement(String imagePath, int timeout) {
		return waitManager.waitForElement(imagePath, timeout);
	}

	/**
	 * Delegates to {@link WaitManager#waitForElement(String, int, boolean)}.
	 *
	 * @param imagePath  path to the PNG sprite
	 * @param timeout    seconds to wait
	 * @param silentMode {@code true} to suppress per-poll {@code [INFO]} lines
	 * @return {@code true} if found in time
	 */
	public boolean waitForElement(String imagePath, int timeout, boolean silentMode) {
		return waitManager.waitForElement(imagePath, timeout, silentMode);
	}

	/**
	 * Delegates to {@link WaitManager#waitForElement(String, int, double)}.
	 *
	 * @param imagePath  path to the PNG sprite
	 * @param timeout    seconds to wait
	 * @param similarity match threshold in the practical range {@code 0.7} to {@code 0.99}
	 * @return {@code true} if found in time
	 */
	public boolean waitForElement(String imagePath, int timeout, double similarity) {
		return waitManager.waitForElement(imagePath, timeout, similarity);
	}

	/**
	 * Delegates to {@link WaitManager#waitForElementWithSimilarity(String, int)}.
	 *
	 * @param imagePath      path to the PNG sprite
	 * @param timeoutSeconds seconds to wait
	 * @return {@code true} if found in time
	 */
	public boolean waitForElementWithSimilarity(String imagePath, int timeoutSeconds) {
		return waitManager.waitForElementWithSimilarity(imagePath, timeoutSeconds);
	}

	/**
	 * Delegates to {@link WaitManager#waitForElementWithSimilarity(String, int, double)}.
	 *
	 * @param imagePath      path to the PNG sprite
	 * @param timeoutSeconds seconds to wait
	 * @param similarity     match threshold ({@code 0.7} to {@code 0.99})
	 * @return {@code true} if found in time
	 */
	public boolean waitForElementWithSimilarity(String imagePath, int timeoutSeconds, double similarity) {
		return waitManager.waitForElementWithSimilarity(imagePath, timeoutSeconds, similarity);
	}

	/**
	 * Delegates to {@link WaitManager#waitForAllImages(List, double, boolean)}.
	 *
	 * @param imageNames list of sprite paths to look for
	 * @param timeout    seconds to wait (decimal)
	 * @param requireAll {@code true} for AND semantics (every sprite must be found),
	 *                   {@code false} for OR semantics (any one is enough)
	 * @return outcome interpreted per {@code requireAll}
	 */
	public boolean waitForAllImages(List<String> imageNames, double timeout, boolean requireAll) {
		return waitManager.waitForAllImages(imageNames, timeout, requireAll);
	}

	/**
	 * Delegates to
	 * {@link WaitManager#waitUntilElementVisibleAndClick(String, int, double)}.
	 *
	 * @param imagePath      path to the PNG sprite
	 * @param timeoutSeconds seconds to wait
	 * @param similarity     match threshold ({@code 0.7} to {@code 0.99})
	 * @return {@code true} if found and clicked
	 */
	public boolean waitUntilElementVisibleAndClick(String imagePath, int timeoutSeconds, double similarity) {
		return waitManager.waitUntilElementVisibleAndClick(imagePath, timeoutSeconds, similarity);
	}

	/**
	 * Delegates to
	 * {@link WaitManager#waitForImageToDisappear(String, int, double, Region)}.
	 *
	 * @param imagePath  path to the PNG sprite to wait on
	 * @param timeout    seconds to wait
	 * @param similarity match threshold ({@code 0.7} to {@code 0.99})
	 * @param region     explicit {@link Region} to search in
	 * @return {@code true} if the sprite is gone in time
	 */
	public boolean waitForImageToDisappear(String imagePath, int timeout, double similarity, Region region) {
		return waitManager.waitForImageToDisappear(imagePath, timeout, similarity, region);
	}

	/**
	 * Delegates to {@link WaitManager#waitForImageToDisappear(String, int, double)}
	 * &mdash; searches the active region.
	 *
	 * @param imagePath  path to the PNG sprite
	 * @param timeout    seconds to wait
	 * @param similarity match threshold ({@code 0.7} to {@code 0.99})
	 * @return {@code true} if gone in time
	 */
	public boolean waitForImageToDisappear(String imagePath, int timeout, double similarity) {
		return waitManager.waitForImageToDisappear(imagePath, timeout, similarity);
	}

	/**
	 * Delegates to {@link WaitManager#waitForScreenStable(int, int)}.
	 *
	 * @param stableTimeMs milliseconds of pixel-identical screenshots required
	 * @param maxWaitMs    milliseconds before giving up
	 * @return {@code true} if a stable window was observed in time
	 */
	public boolean waitForScreenStable(int stableTimeMs, int maxWaitMs) {
		return waitManager.waitForScreenStable(stableTimeMs, maxWaitMs);
	}

	/**
	 * Delegates to {@link WaitManager#verifyImagePresence(String, double)}.
	 *
	 * @param expectedImagePath path to the PNG sprite
	 * @param similarity        match threshold ({@code 0.7} to {@code 0.99})
	 * @return {@code true} if visible right now
	 */
	public boolean verifyImagePresence(String expectedImagePath, double similarity) {
		return waitManager.verifyImagePresence(expectedImagePath, similarity);
	}

	/**
	 * Delegates to {@link WaitManager#verifyImageNotPresent(String)}.
	 *
	 * @param imagePath path to the PNG sprite
	 * @return {@code true} if the sprite is NOT visible right now
	 */
	public boolean verifyImageNotPresent(String imagePath) {
		return waitManager.verifyImageNotPresent(imagePath);
	}

	/**
	 * Delegates to {@link WaitManager#assertElementPresent(String, int, String)}.
	 *
	 * @param imagePath    path to the PNG sprite
	 * @param timeout      seconds to wait
	 * @param errorMessage failure message reported on miss
	 * @return {@code true} on success (the call throws otherwise)
	 */
	public boolean assertElementPresent(String imagePath, int timeout, String errorMessage) {
		return waitManager.assertElementPresent(imagePath, timeout, errorMessage);
	}

	/**
	 * Delegates to
	 * {@link WaitManager#assertElementPresentWithSimilarity(String, int, String, double)}.
	 *
	 * @param imagePath    path to the PNG sprite
	 * @param timeout      seconds to wait
	 * @param errorMessage failure message reported on miss
	 * @param similarity   match threshold ({@code 0.7} to {@code 0.99})
	 * @return {@code true} on success (the call throws otherwise)
	 */
	public boolean assertElementPresentWithSimilarity(String imagePath, int timeout, String errorMessage, double similarity) {
		return waitManager.assertElementPresentWithSimilarity(imagePath, timeout, errorMessage, similarity);
	}

	/**
	 * Delegates to {@link WaitManager#assertElementPresent(Pattern, int, String)}.
	 *
	 * @param pattern      pre-built OculiX {@link Pattern}
	 * @param timeout      seconds to wait
	 * @param errorMessage failure message reported on miss
	 * @return {@code true} on success (the call throws otherwise)
	 */
	public boolean assertElementPresent(Pattern pattern, int timeout, String errorMessage) {
		return waitManager.assertElementPresent(pattern, timeout, errorMessage);
	}

	/**
	 * Delegates to {@link WaitManager#validateFinalVisualState(String, String)}.
	 *
	 * @param scenarioName scenario name used in the report filename
	 * @param stepName     step name appended for context
	 */
	public void validateFinalVisualState(String scenarioName, String stepName) {
		waitManager.validateFinalVisualState(scenarioName, stepName);
	}

	// ═══════════════════════════════════════════════════════════════════════
	// DELEGATIONS - OCRManager
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Delegates to {@link OCRManager#waitForText(String)}.
	 *
	 * @param expectedText substring to find via OCR on the active region
	 * @return {@code true} if found in time
	 */
	public boolean waitForText(String expectedText) {
		return ocrManager.waitForText(expectedText);
	}

	/**
	 * Delegates to {@link OCRManager#waitForText(String, int)}.
	 *
	 * @param expectedText substring to find via OCR
	 * @param timeout      seconds to wait
	 * @return {@code true} if found in time
	 */
	public boolean waitForText(String expectedText, int timeout) {
		return ocrManager.waitForText(expectedText, timeout);
	}

	/**
	 * Delegates to {@link OCRManager#waitForText(String, int, boolean)}.
	 *
	 * @param expectedText substring to find via OCR
	 * @param timeout      seconds to wait
	 * @param leftHalf     {@code true} to restrict the search to the left half of
	 *                     the active region
	 * @return {@code true} if found in time
	 */
	public boolean waitForText(String expectedText, int timeout, boolean leftHalf) {
		return ocrManager.waitForText(expectedText, timeout, leftHalf);
	}

	/**
	 * Delegates to {@link OCRManager#waitForTextVanish(String, int)}.
	 *
	 * @param text           substring expected to disappear
	 * @param timeoutSeconds seconds to wait
	 * @return {@code true} if gone in time
	 */
	public boolean waitForTextVanish(String text, int timeoutSeconds) {
		return ocrManager.waitForTextVanish(text, timeoutSeconds);
	}

	/**
	 * Delegates to {@link OCRManager#waitForTextAndClick(String, int, boolean)}.
	 *
	 * @param targetText substring to find and click
	 * @param timeout    seconds to wait
	 * @param fullRegion {@code true} to search the whole active region;
	 *                   {@code false} for the left half only
	 * @return {@code true} if found and clicked
	 */
	public boolean waitForTextAndClick(String targetText, int timeout, boolean fullRegion) {
		return ocrManager.waitForTextAndClick(targetText, timeout, fullRegion);
	}

	/**
	 * Delegates to {@link OCRManager#clickOnText(String)}.
	 *
	 * <p>One-shot: find the text via OCR right now and click it. No polling, no timeout.</p>
	 *
	 * @param expectedText substring to find via OCR
	 * @return {@code true} if found and clicked
	 */
	public boolean clickOnText(String expectedText) {
		return ocrManager.clickOnText(expectedText);
	}

	/**
	 * Delegates to
	 * {@link OCRManager#detectTextPairInActiveApp(String, String, double)}.
	 *
	 * <p>OCRs the active region and checks that a label and its associated
	 * value appear on the same line (within {@code toleranceY} pixels
	 * vertically). Works on any label/value pair: {@code "Username" / "alice"},
	 * {@code "SKU" / "XYZ-42"}, {@code "N° de suivi" / "TRK-2026-4242"},
	 * {@code "Poids" / "75 kg"}. When {@code value} looks numeric, the
	 * framework silently generates variants (comma/dot separators,
	 * cents/units) to absorb OCR noise on monetary amounts — a bonus that
	 * kicks in transparently and stays invisible for non-numeric values.</p>
	 *
	 * @param label      first string — the anchor label to locate on screen
	 * @param value      second string — the associated value to find on the
	 *                   same row; if numeric, comma/dot separator and
	 *                   cents/units variants are generated automatically
	 * @param toleranceY vertical pixel tolerance for "same row"
	 * @return {@code true} if both are on screen and vertically aligned
	 */
	public boolean detectTextPairInActiveApp(String label, String value, double toleranceY) {
		return ocrManager.detectTextPairInActiveApp(label, value, toleranceY);
	}

	/**
	 * Delegates to {@link OCRManager#waitForTextInRegion(Region, String)}.
	 *
	 * @param searchRegion explicit {@link Region} to OCR
	 * @param targetText   substring to find
	 * @return {@code true} if found
	 */
	public boolean waitForTextInRegion(Region searchRegion, String targetText) {
		return ocrManager.waitForTextInRegion(searchRegion, targetText);
	}

	/**
	 * Delegates to {@link OCRManager#detectTextAndClick(Region, String)}.
	 *
	 * @param searchRegion explicit {@link Region} to OCR
	 * @param targetText   substring to find and click
	 * @return {@code true} if found and clicked
	 */
	public boolean detectTextAndClick(Region searchRegion, String targetText) {
		return ocrManager.detectTextAndClick(searchRegion, targetText);
	}

	// ═══════════════════════════════════════════════════════════════════════
	// DELEGATIONS - RegionManager
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Delegates to {@link RegionManager#findRegionBelow(String, int)}.
	 *
	 * @param imagePath path to the anchor PNG sprite
	 * @param height    height in pixels of the returned region
	 * @return the computed sub-region, or {@code null} if the anchor was not found
	 */
	public Region findRegionBelow(String imagePath, int height) {
		return regionManager.findRegionBelow(imagePath, height);
	}

	/**
	 * Delegates to {@link RegionManager#validateRegion(String, String, int)}.
	 *
	 * <p>Behaves like {@link #findRegionBelow(String, int)} but reports
	 * {@code errorMessage} when the anchor is missing.</p>
	 *
	 * @param imagePath    path to the anchor PNG sprite
	 * @param errorMessage failure message used when the anchor is not found
	 * @param height       height in pixels of the returned region
	 * @return the computed sub-region, or {@code null} if the anchor was not found
	 */
	public Region validateRegion(String imagePath, String errorMessage, int height) {
		return regionManager.validateRegion(imagePath, errorMessage, height);
	}

	/**
	 * Delegates to
	 * {@link RegionManager#performScrollAndFind(String, String, int, int, String)}.
	 *
	 * @param referenceImagePath anchor PNG to scroll relative to
	 * @param targetImagePath    sprite to look for after each scroll step
	 * @param scrollDistance     pixels per scroll step
	 * @param maxAttempts        give-up count
	 * @param direction          one of {@code "up"}, {@code "down"}, {@code "left"}, {@code "right"}
	 * @return {@code true} if the target sprite is found in time
	 */
	public boolean performScrollAndFind(String referenceImagePath, String targetImagePath,
			int scrollDistance, int maxAttempts, String direction) {
		return regionManager.performScrollAndFind(referenceImagePath, targetImagePath, scrollDistance, maxAttempts, direction);
	}

	/**
	 * Delegates to
	 * {@link RegionManager#performScrollAndFind(String, String, int, int)} &mdash;
	 * scrolls down implicitly.
	 *
	 * @param referenceImagePath anchor PNG
	 * @param targetImagePath    sprite to look for after each scroll step
	 * @param scrollDistance     pixels per scroll step
	 * @param maxAttempts        give-up count
	 * @return {@code true} if the target sprite is found in time
	 */
	public boolean performScrollAndFind(String referenceImagePath, String targetImagePath, int scrollDistance,
			int maxAttempts) {
		return regionManager.performScrollAndFind(referenceImagePath, targetImagePath, scrollDistance, maxAttempts);
	}

	/**
	 * Delegates to
	 * {@link RegionManager#performScrollAndFindText(String, String, int, int)}.
	 *
	 * @param referenceImagePath anchor PNG
	 * @param targetText         substring to find via OCR after each scroll step
	 * @param scrollDistance     pixels per scroll step
	 * @param maxAttempts        give-up count
	 * @return {@code true} if the text is found in time
	 */
	public boolean performScrollAndFindText(String referenceImagePath, String targetText, int scrollDistance,
			int maxAttempts) {
		return regionManager.performScrollAndFindText(referenceImagePath, targetText, scrollDistance, maxAttempts);
	}

	/**
	 * Delegates to
	 * {@link RegionManager#scrollVerticallyFromLeft(double, double, boolean)}.
	 *
	 * @param xRatioFromLeft horizontal anchor as a ratio of the active region's width ({@code 0.0} to {@code 1.0})
	 * @param scrollRatio    vertical scroll distance as a ratio of the active region's height
	 * @param directionUp    {@code true} for up, {@code false} for down
	 */
	public void scrollVerticallyFromLeft(double xRatioFromLeft, double scrollRatio, boolean directionUp) {
		regionManager.scrollVerticallyFromLeft(xRatioFromLeft, scrollRatio, directionUp);
	}

	/**
	 * Delegates to {@link RegionManager#extractTextNearImage(String, double, int)}.
	 *
	 * <p>OCRs a horizontal strip around the located sprite.</p>
	 *
	 * @param imagePath  anchor PNG
	 * @param similarity match threshold ({@code 0.7} to {@code 0.99})
	 * @param marginX    horizontal pixels to extend on each side
	 * @return the OCR'd text
	 * @throws FindFailed if the anchor was not found
	 */
	public String extractTextNearImage(String imagePath, double similarity, int marginX) throws FindFailed {
		return regionManager.extractTextNearImage(imagePath, similarity, marginX);
	}

	// Note: extractTextNearImage() (read OCR near an anchor image) used to live
	// here against an external PaddleOCR HTTP server. With OculiX embedding
	// Tesseract natively via Legerix, the equivalent is now a one-liner using
	// Region.text() — see RegionManager.extractTextNearImage(...).

	/**
	 * Delegates to
	 * {@link RegionManager#clickOnInputByRowAndColumn(String, String, String)}.
	 *
	 * <p>Clicks the input cell located by table row (matched by OCR text) and
	 * column (anchored on a unique header label). Survives table layouts that
	 * change with language, theme, or resolution.</p>
	 *
	 * @param columnUnique      header that uniquely identifies the column (anchor)
	 * @param rowIdentifierText text that identifies the target row (case-insensitive contains match)
	 * @param columnHeaderText  full header label of the target column, vertically aligned with the anchor
	 * @return {@code true} if the cell was found and clicked
	 */
	public boolean clickOnInputByRowAndColumn(String columnUnique, String rowIdentifierText, String columnHeaderText) {
		return regionManager.clickOnInputByRowAndColumn(columnUnique, rowIdentifierText, columnHeaderText);
	}

	// ═══════════════════════════════════════════════════════════════════════
	// DELEGATIONS - CaptureManager
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Delegates to {@link CaptureManager#captureScreen(String)}.
	 *
	 * @param savePath filesystem path of the PNG to write
	 */
	public void captureScreen(String savePath) {
		captureManager.captureScreen(savePath);
	}

	/**
	 * Delegates to {@link CaptureManager#logInfo(String)}.
	 *
	 * <p>Instance method on the façade &mdash; distinct from
	 * {@link KeywordUtil#logInfo(String)}.</p>
	 *
	 * @param message string to log
	 */
	public void logInfo(String message) {
		captureManager.logInfo(message);
	}

	/**
	 * Delegates to {@link CaptureManager#logError(String)}.
	 *
	 * @param message string to log
	 */
	public void logError(String message) {
		captureManager.logError(message);
	}

	/**
	 * Delegates to {@link CaptureManager#showAutoClosingPopup(String, int)}.
	 *
	 * @param message        text to display
	 * @param durationMillis milliseconds before the popup auto-closes
	 */
	public void showAutoClosingPopup(String message, int durationMillis) {
		captureManager.showAutoClosingPopup(message, durationMillis);
	}

	// ═══════════════════════════════════════════════════════════════════════
	// KEPT IN PLACE - not delegated
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Focuses an application by its window title, then clicks the centre of its window.
	 *
	 * <p>Touches {@link App}, {@link Region}, and click in one shot &mdash; does
	 * not fit cleanly under any single specialised manager and is therefore kept
	 * here. Failures are logged via {@link #logError(String)} rather than thrown.</p>
	 *
	 * <p>The capital {@code S} in the method name is historical and preserved for
	 * source compatibility &mdash; treat it like a regular method.</p>
	 *
	 * @param focusedApp window title (or matching pattern) passed to
	 *                   {@link App#focus(String)}
	 */
	public void ScreenClick(String focusedApp) {
		try {
			App app = App.focus(focusedApp);
			if (app != null && app.window() != null) {
				Region appWindow = app.window();
				int centerX = appWindow.getX() + appWindow.getW() / 2;
				int centerY = appWindow.getY() + appWindow.getH() / 2;
				appWindow.click(centerX, centerY);
				logInfo("Clicked at the application center: " + focusedApp);
			} else {
				logError("Application window not found: " + focusedApp);
			}
		} catch (Exception e) {
			logError("Error while clicking the application: " + e.getMessage());
		}
	}
}
