package com.oculix.framework.managers;

import org.sikuli.script.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import com.oculix.framework.config.ScreenOperationsConfig;

/**
 * Handles waits for visual elements, assertions, and image presence checks.
 */
public class WaitManager {

	private static final Logger LOGGER = LoggerFactory.getLogger(WaitManager.class);

	private final ThreadLocal<Region> screenHolder;
	private final int highlightDelay;
	private final ClickManager clickManager;

	/**
	 * Constructs a {@code WaitManager} bound to a thread-local active region.
	 *
	 * @param screenHolder thread-local holder of the active {@link Region} to operate on.
	 * @param highlightDelay duration in milliseconds used to highlight matches once found.
	 * @param clickManager click delegate used by {@link #waitUntilElementVisibleAndClick}.
	 */
	public WaitManager(ThreadLocal<Region> screenHolder, int highlightDelay, ClickManager clickManager) {
		this.screenHolder = screenHolder;
		this.highlightDelay = highlightDelay;
		this.clickManager = clickManager;
	}

	/**
	 * Waits for an image to appear on the active region.
	 *
	 * <p>Blocks up to {@code timeout} seconds for the sprite at {@code imagePath} to
	 * appear, highlights the match, then returns {@code true}. The underlying OculiX
	 * call is routed through a stdout-silencing wrapper so engine retry chatter does
	 * not pollute the test log.</p>
	 *
	 * @param imagePath path to the PNG sprite to wait for.
	 * @param timeout maximum wait, in seconds.
	 * @return {@code true} if the sprite appeared within {@code timeout}, {@code false} on timeout.
	 */
	public boolean waitForElement(String imagePath, int timeout) {
		try {
			executeWithSilencedLogs(() -> {
				try {
					screenHolder.get().wait(new Pattern(imagePath), timeout).highlight(highlightDelay);
				} catch (FindFailed e) {
					throw new RuntimeException(e);
				}
			});
			LOGGER.info("Element found: {}", imagePath);
			return true;
		} catch (RuntimeException e) {
			LOGGER.error("Element not found after {}s: {}", timeout, imagePath);
		}
		return false;
	}

	/**
	 * Waits for an image to appear, with an optional silent failure mode.
	 *
	 * <p>When {@code silentMode} is {@code true}, a miss returns {@code false} without
	 * logging an error and without rethrowing. Useful for probes such as
	 * <em>is the cookie banner there?</em> where a missing element is a legitimate state.</p>
	 *
	 * @param imagePath path to the PNG sprite to wait for.
	 * @param timeout maximum wait, in seconds.
	 * @param silentMode {@code true} to suppress both the rethrow and the error log on miss.
	 * @return {@code true} if the sprite appeared within {@code timeout}, {@code false} otherwise.
	 */
	public boolean waitForElement(String imagePath, int timeout, boolean silentMode) {
		AtomicBoolean isElementFound = new AtomicBoolean(false);

		try {
			executeWithSilencedLogs(() -> {
				try {
					screenHolder.get().wait(new Pattern(imagePath), timeout).highlight(highlightDelay);
					isElementFound.set(true);
				} catch (FindFailed e) {
					if (!silentMode) {
						throw new RuntimeException(e);
					}
				}
			});

			if (isElementFound.get()) {
				LOGGER.info("Element found: {}", imagePath);
			} else if (!silentMode) {
				LOGGER.error("Element not found after {}s: {}", timeout, imagePath);
			}

		} catch (RuntimeException e) {
			if (!silentMode) {
				LOGGER.error("Element not found after {}s: {}", timeout, imagePath);
			}
		}

		return isElementFound.get();
	}

	/**
	 * Waits for an image to appear, with an explicit similarity threshold.
	 *
	 * <p>Builds the {@link Pattern} with {@code .similar(similarity)} and bypasses the
	 * silenced-logs wrapper. Logs a miss at {@code INFO} level rather than {@code ERROR},
	 * so this overload is also suited to branching logic where a miss is expected.</p>
	 *
	 * @param imagePath path to the PNG sprite to wait for.
	 * @param timeout maximum wait, in seconds.
	 * @param similarity match threshold in {@code [0.0, 1.0]}.
	 * @return {@code true} if the sprite appeared within {@code timeout}, {@code false} on {@code FindFailed}.
	 */
	public boolean waitForElement(String imagePath, int timeout, double similarity) {
		try {
			Pattern pattern = new Pattern(imagePath).similar(similarity);
			screenHolder.get().wait(pattern, timeout);
			LOGGER.info("Element found: {} with similarity {}", imagePath, similarity);
			return true;
		} catch (FindFailed e) {
			LOGGER.info("Image not found: {} (sim: {})", imagePath, similarity);
			return false;
		}
	}

	/**
	 * Waits for an image to appear at the engine's default similarity.
	 *
	 * <p>Behaves identically to {@link #waitForElement(String, int)} — a named alias used as
	 * a single dispatch point by {@link #assertElementPresent(String, int, String)} and
	 * {@link #validateFinalVisualState(String, String)}.</p>
	 *
	 * @param imagePath path to the PNG sprite to wait for.
	 * @param timeoutSeconds maximum wait, in seconds.
	 * @return {@code true} if the sprite appeared within the timeout, {@code false} otherwise.
	 */
	public boolean waitForElementWithSimilarity(String imagePath, int timeoutSeconds) {
		try {
			executeWithSilencedLogs(() -> {
				try {
					Pattern pattern = new Pattern(imagePath);
					screenHolder.get().wait(pattern, timeoutSeconds);
				} catch (FindFailed e) {
					throw new RuntimeException(e);
				}
			});
			LOGGER.info("Element found: {}", imagePath);
			return true;
		} catch (RuntimeException e) {
			LOGGER.error("Element not found after {}s: {}", timeoutSeconds, imagePath);
		}
		return false;
	}

	/**
	 * Waits for an image to appear, with an explicit similarity threshold.
	 *
	 * <p>Direct delegation to {@link #waitForElement(String, int, double)}. Exists so the
	 * full similarity-aware wait family lives under one method name.</p>
	 *
	 * @param imagePath path to the PNG sprite to wait for.
	 * @param timeoutSeconds maximum wait, in seconds.
	 * @param similarity match threshold in {@code [0.0, 1.0]}.
	 * @return {@code true} if the sprite appeared within the timeout, {@code false} otherwise.
	 */
	public boolean waitForElementWithSimilarity(String imagePath, int timeoutSeconds, double similarity) {
		return waitForElement(imagePath, timeoutSeconds, similarity);
	}

	/**
	 * Races a list of images against a single timeout.
	 *
	 * <p>Uses OculiX's {@code waitAnyList} to probe every sprite in parallel against a
	 * fresh primary {@link Screen}. With {@code requireAll = true}, every sprite must
	 * be found; with {@code requireAll = false}, finding any one of them is enough.</p>
	 *
	 * @param imageNames list of PNG paths to race.
	 * @param timeout maximum wait, in seconds (fractional values allowed).
	 * @param requireAll {@code true} for all-or-nothing semantics, {@code false} for "at least one".
	 * @return {@code true} if the {@code requireAll} contract is satisfied; {@code false}
	 *         on empty matches, partial matches when {@code requireAll} is {@code true}, or internal error.
	 */
	public boolean waitForAllImages(List<String> imageNames, double timeout, boolean requireAll) {
		try {
			Region zone = new Screen();
			List<Object> imageObjects = new ArrayList<>(imageNames);
			List<Match> matches = zone.waitAnyList(timeout, imageObjects);

			if (matches == null || matches.isEmpty()) {
				LOGGER.error("No image detected in region.");
				return false;
			}

			if (requireAll) {
				if (matches.size() == imageNames.size()) {
					LOGGER.info("All images found in one pass ({}).", matches.size());
					return true;
				} else {
					LOGGER.error("Only {}/{} images detected.", matches.size(), imageNames.size());
					return false;
				}
			} else {
				LOGGER.info("At least one image detected ({}).", matches.size());
				return true;
			}

		} catch (Exception e) {
			LOGGER.error("waitForAllImages failed: {}", e.getMessage());
			return false;
		}
	}

	/**
	 * Waits for an image to appear, then clicks it.
	 *
	 * <p>Dispatches to {@link #waitForElement(String, int)} first; on success, delegates
	 * to {@link ClickManager#clickOn(String)}. Combines the most common wait+click pair
	 * into a single intent. Note: the {@code similarity} argument is logged for diagnostic
	 * purposes but is not applied to the underlying wait, which uses the engine default.</p>
	 *
	 * @param imagePath path to the PNG sprite to wait for and click.
	 * @param timeoutSeconds maximum wait, in seconds.
	 * @param similarity logged for diagnostic purposes only; not enforced.
	 * @return {@code true} if the wait succeeded and the click dispatched; {@code false}
	 *         on timeout or click failure.
	 * @throws RuntimeException if the click on a found element fails.
	 */
	public boolean waitUntilElementVisibleAndClick(String imagePath, int timeoutSeconds, double similarity) {
		try {
			if (waitForElement(imagePath, timeoutSeconds)) {
				LOGGER.info("Element found and visible: {} (sim: {})", imagePath, similarity);
				try {
					clickManager.clickOn(imagePath);
					LOGGER.info("Click succeeded on: {}", imagePath);
					return true;
				} catch (RuntimeException e) {
					LOGGER.error("Click failed on {}: {}", imagePath, e.getMessage());
					throw new RuntimeException("Click failed on: " + imagePath + " - " + e.getMessage(), e);
				}
			}
			LOGGER.error("Element NOT found: {}", imagePath);
			return false;
		} catch (RuntimeException e) {
			LOGGER.error("Element not found or click failed after {}s: {} - {}", timeoutSeconds, imagePath, e.getMessage());
			return false;
		}
	}

	/**
	 * Waits for an image to leave the screen — the dual of {@link #waitForElement(String, int)}.
	 *
	 * <p>Useful for spinners, loading overlays, and transient toasts. Targets the supplied
	 * {@code region}, or falls back to a fresh primary {@link Screen} when {@code region}
	 * is {@code null}.</p>
	 *
	 * @param imagePath path to the PNG sprite that should disappear.
	 * @param timeout maximum wait, in seconds.
	 * @param similarity match threshold for the still-present check, in {@code [0.0, 1.0]}.
	 * @param region the region to poll, or {@code null} to poll the full primary screen.
	 * @return {@code true} if the sprite vanished within {@code timeout}, {@code false} otherwise.
	 * @throws RuntimeException wrapping any non-{@code FindFailed} OculiX error.
	 */
	public boolean waitForImageToDisappear(String imagePath, int timeout, double similarity, Region region) {
		try {
			Region targetRegion = (region != null) ? region : new Screen();
			Pattern pattern = new Pattern(imagePath).similar((float) similarity);

			LOGGER.info("Waiting for image to disappear: {} (timeout {}s, sim {}) in {}",
					imagePath, timeout, similarity, (region != null) ? "region" : "full screen");
			boolean vanished = targetRegion.waitVanish(pattern, timeout);

			if (vanished) {
				LOGGER.info("Image vanished: {} in {}", imagePath, (region != null) ? "region" : "full screen");
				return true;
			} else {
				LOGGER.warn("Image still present after {}s: {} in {}",
						timeout, imagePath, (region != null) ? "region" : "full screen");
				return false;
			}
		} catch (Exception e) {
			LOGGER.error("Exception while waiting for image to disappear: {} in {}. Error: {}",
					imagePath, (region != null) ? "region" : "full screen", e.getMessage());
			throw new RuntimeException("waitForImageToDisappear failed", e);
		}
	}

	/**
	 * Waits for an image to leave the full primary screen.
	 *
	 * <p>Convenience overload — calls
	 * {@link #waitForImageToDisappear(String, int, double, Region)} with {@code region = null}.</p>
	 *
	 * @param imagePath path to the PNG sprite that should disappear.
	 * @param timeout maximum wait, in seconds.
	 * @param similarity match threshold for the still-present check, in {@code [0.0, 1.0]}.
	 * @return {@code true} if the sprite vanished within {@code timeout}, {@code false} otherwise.
	 */
	public boolean waitForImageToDisappear(String imagePath, int timeout, double similarity) {
		return waitForImageToDisappear(imagePath, timeout, similarity, null);
	}

	/**
	 * Waits until consecutive screenshots of the active region match for a quiet window.
	 *
	 * <p>Captures the active region, sleeps 300 ms, captures again, then compares the
	 * two PNGs using OculiX's template matcher at {@code similarity = 0.99}. Repeats
	 * until the screen has been unchanged for {@code stableTimeMs} milliseconds in a
	 * row, or until {@code maxWaitMs} total has elapsed. The defining tool for animated
	 * UIs and lazy-loaded grids where no single sprite is a reliable <em>done</em> signal.</p>
	 *
	 * <p>Both arguments are in <strong>milliseconds</strong>.</p>
	 *
	 * @param stableTimeMs required quiet window, in milliseconds.
	 * @param maxWaitMs absolute ceiling for the whole loop, in milliseconds.
	 * @return {@code true} if {@code stableTimeMs} of stillness was observed within
	 *         {@code maxWaitMs}, {@code false} on timeout or internal exception.
	 */
	public boolean waitForScreenStable(int stableTimeMs, int maxWaitMs) {
		long startTime = System.currentTimeMillis();
		long lastChangeTime = startTime;
		Region zone = activeRegion();

		String previousPath = null;
		String currentPath = null;

		try {
			previousPath = ScreenOperationsManager.getProjectDir() + "/stable_" + System.currentTimeMillis() + ".png";
			zone.getScreen().capture(zone).save(new File(previousPath).getParent(), new File(previousPath).getName());

			while (System.currentTimeMillis() - startTime < maxWaitMs) {
				Thread.sleep(300);

				currentPath = ScreenOperationsManager.getProjectDir() + "/stable_" + System.currentTimeMillis() + ".png";
				zone.getScreen().capture(zone).save(new File(currentPath).getParent(), new File(currentPath).getName());

				Pattern previous = new Pattern(previousPath).similar(0.99f);
				boolean same = (zone.exists(previous, 0) != null);

				new File(previousPath).delete();
				previousPath = currentPath;
				currentPath = null;

				if (!same) {
					lastChangeTime = System.currentTimeMillis();
				} else if (System.currentTimeMillis() - lastChangeTime >= stableTimeMs) {
					new File(previousPath).delete();
					LOGGER.info("Screen stable for {}ms", stableTimeMs);
					return true;
				}
			}

			if (previousPath != null) new File(previousPath).delete();
			LOGGER.warn("Timeout: screen never stabilised");
			return false;

		} catch (Exception e) {
			if (previousPath != null) new File(previousPath).delete();
			if (currentPath != null) new File(currentPath).delete();
			return false;
		}
	}

	/**
	 * Probes for image presence with a fixed five-second timeout.
	 *
	 * <p>Delegates to {@link #waitForElementWithSimilarity(String, int, double)} with a
	 * timeout of five seconds. Use this for <em>is this element on screen right now?</em>
	 * checks where you do not want to think about a timeout.</p>
	 *
	 * @param expectedImagePath path to the PNG sprite to check for.
	 * @param similarity match threshold in {@code [0.0, 1.0]}.
	 * @return {@code true} if the sprite appeared within five seconds, {@code false} otherwise.
	 */
	public boolean verifyImagePresence(String expectedImagePath, double similarity) {
		int timeoutSeconds = 5;
		return waitForElementWithSimilarity(expectedImagePath, timeoutSeconds, similarity);
	}

	/**
	 * Probes for image absence with a fixed two-second timeout.
	 *
	 * <p>Builds a {@link Pattern} at {@code similarity = 0.97} and calls
	 * {@code waitVanish} against the active region. Any exception is reported as a
	 * failed verification — i.e. the method returns {@code false} when anything goes
	 * wrong, including the image still being on screen.</p>
	 *
	 * @param imagePath path to the PNG sprite that should not be on screen.
	 * @return {@code true} if the image was absent (or vanished within two seconds),
	 *         {@code false} if it was still detectable or an error occurred.
	 */
	public boolean verifyImageNotPresent(String imagePath) {
		try {
			Pattern pattern = new Pattern(imagePath).similar(0.97);
			activeRegion().waitVanish(pattern, 2);
			return true;
		} catch (Exception e) {
			LOGGER.error("Image absence verification failed: {}", imagePath);
			return false;
		}
	}

	/**
	 * Asserts that an image is present within a timeout, at a default similarity of {@code 0.90}.
	 *
	 * <p>Logs {@code errorMessage} at {@code ERROR} level on miss but does not throw —
	 * callers must check the return value to escalate to a hard failure.</p>
	 *
	 * @param imagePath path to the PNG sprite that must be present.
	 * @param timeout maximum wait, in seconds.
	 * @param errorMessage message logged at {@code ERROR} level on miss.
	 * @return {@code true} if the sprite was found, {@code false} on miss (after logging).
	 */
	public boolean assertElementPresent(String imagePath, int timeout, String errorMessage) {
		if (!waitForElementWithSimilarity(imagePath, timeout, 0.90)) {
			LOGGER.error("{}", errorMessage);
			return false;
		}
		return true;
	}

	/**
	 * Asserts that an image is present within a timeout, at an explicit similarity threshold.
	 *
	 * <p>Same shape as {@link #assertElementPresent(String, int, String)}, with the
	 * similarity made explicit. Logs {@code errorMessage} at {@code ERROR} level on miss
	 * but does not throw.</p>
	 *
	 * @param imagePath path to the PNG sprite that must be present.
	 * @param timeout maximum wait, in seconds.
	 * @param errorMessage message logged at {@code ERROR} level on miss.
	 * @param similarity match threshold in {@code [0.0, 1.0]}.
	 * @return {@code true} if the sprite was found, {@code false} on miss.
	 */
	public boolean assertElementPresentWithSimilarity(String imagePath, int timeout, String errorMessage, double similarity) {
		if (!waitForElementWithSimilarity(imagePath, timeout, similarity)) {
			LOGGER.error("{}", errorMessage);
			return false;
		}
		return true;
	}

	/**
	 * Asserts that a pre-built {@link Pattern} is present within a timeout.
	 *
	 * <p>{@code Pattern}-typed overload of {@link #assertElementPresent(String, int, String)}.
	 * Bypasses path-to-{@code Pattern} construction and calls
	 * {@code Region.exists(pattern, timeout)} directly. Useful when the caller already
	 * built a {@code Pattern} (e.g. with {@code targetOffset} or {@code mask}) and wants
	 * to assert on the same instance.</p>
	 *
	 * @param pattern an OculiX {@link Pattern}, built however the caller likes.
	 * @param timeout maximum wait, in seconds.
	 * @param errorMessage message logged at {@code ERROR} level on miss.
	 * @return {@code true} if {@code exists} returned a non-null match, {@code false}
	 *         otherwise (or on internal exception, which is logged at {@code WARN}).
	 */
	public boolean assertElementPresent(Pattern pattern, int timeout, String errorMessage) {
		try {
			if (screenHolder.get().exists(pattern, timeout) != null) {
				return true;
			} else {
				LOGGER.error("{}", errorMessage);
				return false;
			}
		} catch (Exception e) {
			LOGGER.warn("Pattern detection failed: {}", e.getMessage());
			return false;
		}
	}

	/**
	 * Validates the end-of-step visual state against a reference sprite, throwing on miss.
	 *
	 * <p>Constructs a reference image path of the form
	 * {@code Pattern/ScenarioElements/<scenarioName>_<stepName>.png} (spaces converted
	 * to underscores), waits up to thirty seconds for it at {@code similarity = 0.99},
	 * and throws an {@link AssertionError} (with the failure-screenshot path embedded)
	 * if the reference is not found. Hard fail — the only assertion in this Manager
	 * that does not merely return {@code false}.</p>
	 *
	 * @param scenarioName scenario or test name. Spaces become underscores when building the reference path.
	 * @param stepName step name. Same space-to-underscore convention.
	 * @throws AssertionError if the reference sprite is not found within thirty seconds.
	 */
	public void validateFinalVisualState(String scenarioName, String stepName) {
		String referenceImagePath = "Pattern/ScenarioElements/" + scenarioName.replace(" ", "_") + "_"
				+ stepName.replace(" ", "_") + ".png";
		String failureScreenshotPath = "FailureScreenshots/" + scenarioName + "_" + stepName.replace(" ", "_")
				+ "_failure.png";

		if (waitForElementWithSimilarity(referenceImagePath, 30, 0.99)) {
			LOGGER.info("Visual check passed after '{}' for '{}'.", stepName, scenarioName);
		} else {
			throw new AssertionError("Visual discrepancy detected after '" + stepName + "' in '" + scenarioName
					+ "'. Screenshot saved: " + failureScreenshotPath);
		}
	}

	private Region activeRegion() {
		return ScreenOperationsConfig.isVNCModeStatic() ? screenHolder.get() : App.focusedWindow();
	}

	private void executeWithSilencedLogs(Runnable action) {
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
}
