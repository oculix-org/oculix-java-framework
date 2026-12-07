package com.oculix.framework.managers;

import org.sikuli.script.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.Rectangle;
import java.io.File;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import com.oculix.framework.config.ScreenOperationsConfig;
import com.oculix.framework.ocr.PaddleOCRHttpClient;

/**
 * Handles all OCR operations: text detection, text wait, click on text.
 *
 * <p>Most methods route through the PaddleOCR HTTP sidecar via
 * {@link PaddleOCRHttpClient}; {@link #waitForTextInRegion(Region, String)} and
 * {@link #detectTextAndClick(Region, String)} use OculiX's built-in
 * Tesseract-backed {@link OCR#readWords(Region, java.util.Map)} instead. The
 * active search zone is resolved per call from the constructor-injected
 * {@code screenHolder}, falling back to {@link App#focusedWindow()} when VNC
 * mode is off.
 */
public class OCRManager {

	private static final Logger LOGGER = LoggerFactory.getLogger(OCRManager.class);

	private final ThreadLocal<Region> screenHolder;

	/**
	 * Builds a Manager that resolves its active region from the supplied
	 * thread-local holder.
	 *
	 * @param screenHolder thread-local supplying the current search region; may
	 *                     hold {@code null} when no region is bound, in which
	 *                     case methods fall back to {@link App#focusedWindow()}
	 *                     where applicable
	 */
	public OCRManager(ThreadLocal<Region> screenHolder) {
		this.screenHolder = screenHolder;
	}

	/**
	 * Polls the active region for {@code expectedText} with a fixed 10-second
	 * budget.
	 *
	 * <p>Captures the current region every 500 ms, ships the PNG to the
	 * PaddleOCR sidecar, and returns on the first match. Internal exceptions
	 * are swallowed and the loop keeps retrying until the deadline.
	 *
	 * @param expectedText literal string to search for; matched as
	 *                     {@code contains} against the sidecar's normalised
	 *                     candidates
	 * @return {@code true} if the text appeared within 10 seconds,
	 *         {@code false} once the deadline elapsed
	 */
	public boolean waitForText(String expectedText) {
		long endTime = System.currentTimeMillis() + 10000;

		while (System.currentTimeMillis() < endTime) {
			String tmpPath = null;
			try {
				if (screenHolder.get() == null) {
					Thread.sleep(500);
					continue;
				}

				tmpPath = ScreenOperationsManager.getProjectDir() + "/ocr_" + System.currentTimeMillis() + ".png";
				ScreenImage img = activeRegion().getScreen().capture(activeRegion());
				img.save(new File(tmpPath).getParent(), new File(tmpPath).getName());

				String json = PaddleOCRHttpClient.recognize(tmpPath);
				int[] coords = PaddleOCRHttpClient.findTextCoordinates(json, expectedText);

				if (coords != null) {
					LOGGER.info("Text found: '{}'", expectedText);
					return true;
				}

				Thread.sleep(500);

			} catch (Exception e) {
				// keep retrying
			} finally {
				if (tmpPath != null) new File(tmpPath).delete();
			}
		}

		LOGGER.warn("Text not found after 10s: {}", expectedText);
		return false;
	}

	/**
	 * Polls the active region for {@code expectedText} with a caller-supplied
	 * timeout.
	 *
	 * <p>Same polling shape as {@link #waitForText(String)}: capture, send to
	 * the PaddleOCR sidecar, sleep 500 ms, retry. Exceptions inside the loop
	 * are swallowed.
	 *
	 * @param expectedText literal string to search for
	 * @param timeout      wait budget in seconds
	 * @return {@code true} on the first match, {@code false} once
	 *         {@code timeout} seconds have elapsed without one
	 */
	public boolean waitForText(String expectedText, int timeout) {
		long endTime = System.currentTimeMillis() + timeout * 1000L;

		while (System.currentTimeMillis() < endTime) {
			String tmpPath = null;
			try {
				if (screenHolder.get() == null) {
					Thread.sleep(500);
					continue;
				}

				tmpPath = ScreenOperationsManager.getProjectDir() + "/ocr_" + System.currentTimeMillis() + ".png";
				ScreenImage img = screenHolder.get().getScreen().capture(screenHolder.get());
				img.save(new File(tmpPath).getParent(), new File(tmpPath).getName());

				String json = PaddleOCRHttpClient.recognize(tmpPath);
				int[] coords = PaddleOCRHttpClient.findTextCoordinates(json, expectedText);

				if (coords != null) {
					LOGGER.info("Text found: '{}'", expectedText);
					return true;
				}

				Thread.sleep(500);

			} catch (Exception e) {
				// keep retrying
			} finally {
				if (tmpPath != null) new File(tmpPath).delete();
			}
		}

		LOGGER.warn("Text not found after {}s: {}", timeout, expectedText);
		return false;
	}

	/**
	 * Polls one vertical half of the active region for {@code expectedText}.
	 *
	 * <p>Useful for split-screen layouts where the same string may appear on
	 * both sides and only one side is relevant. The capture is cropped to
	 * {@code zone.getW() / 2} before being shipped to the PaddleOCR sidecar.
	 * Unlike the other overloads, this one falls back to
	 * {@link App#focusedWindow()} when {@code screenHolder.get()} is
	 * {@code null}.
	 *
	 * @param expectedText literal string to search for
	 * @param timeout      wait budget in seconds
	 * @param leftHalf     {@code true} to scan only the left half,
	 *                     {@code false} to scan only the right half
	 * @return {@code true} on the first match within the chosen half,
	 *         {@code false} after {@code timeout} seconds
	 */
	public boolean waitForText(String expectedText, int timeout, boolean leftHalf) {
		long endTime = System.currentTimeMillis() + timeout * 1000L;

		while (System.currentTimeMillis() < endTime) {
			String tmpPath = null;
			try {
				Region zone = (screenHolder.get() != null) ? screenHolder.get() : App.focusedWindow();
				if (zone == null) {
					Thread.sleep(500);
					continue;
				}

				int x = leftHalf ? zone.getX() : zone.getX() + zone.getW() / 2;
				int w = zone.getW() / 2;

				tmpPath = ScreenOperationsManager.getProjectDir() + "/ocr_" + System.currentTimeMillis() + ".png";
				ScreenImage img = zone.getScreen().capture(x, zone.getY(), w, zone.getH());
				img.save(new File(tmpPath).getParent(), new File(tmpPath).getName());

				String json = PaddleOCRHttpClient.recognize(tmpPath);
				int[] coords = PaddleOCRHttpClient.findTextCoordinates(json, expectedText);

				if (coords != null) {
					LOGGER.info("Text found: '{}' ({})", expectedText, leftHalf ? "left" : "right");
					return true;
				}

				Thread.sleep(500);

			} catch (Exception e) {
				// keep retrying
			} finally {
				if (tmpPath != null) new File(tmpPath).delete();
			}
		}

		LOGGER.warn("Text not found after {}s: {}", timeout, expectedText);
		return false;
	}

	/**
	 * Waits until {@code text} is no longer detected on screen, the inverse of
	 * {@link #waitForText(String, int)}.
	 *
	 * <p>Calls {@code waitForText(text, 1)} every 500 ms and returns as soon as
	 * the inner call fails to find the text. Useful for spinners, loading
	 * overlays, and transient banners.
	 *
	 * @param text           literal string expected to disappear
	 * @param timeoutSeconds total wait budget in seconds before giving up
	 * @return {@code true} if the text was gone within the budget,
	 *         {@code false} if it was still on screen at the deadline
	 */
	public boolean waitForTextVanish(String text, int timeoutSeconds) {
		try {
			int elapsed = 0;
			int interval = 500;
			while (elapsed < timeoutSeconds * 1000) {
				boolean found = waitForText(text, 1);
				if (!found) {
					LOGGER.info("Text vanished: {}", text);
					return true;
				}
				Thread.sleep(interval);
				elapsed += interval;
			}
			LOGGER.error("Text still present after {}s: {}", timeoutSeconds, text);
		} catch (Exception e) {
			LOGGER.error("OCR error during waitForTextVanish: {}", e.getMessage());
		}
		return false;
	}

	/**
	 * OCRs the active region (or one half at a time) and clicks the centre of
	 * the first match.
	 *
	 * <p>When {@code fullRegion} is {@code true} the whole region is scanned in
	 * one pass; when {@code false} the left half is scanned first and the right
	 * half only if the left missed. The body makes a single pass and does not
	 * loop on {@code timeout} — treat the call as one-shot.
	 *
	 * @param targetText literal string to find and click
	 * @param timeout    accepted for signature symmetry with
	 *                   {@link #waitForText(String, int)}; not used by the
	 *                   current implementation
	 * @param fullRegion {@code true} to OCR the whole region, {@code false} to
	 *                   try left half then right half
	 * @return {@code true} if the text was found and the click was dispatched,
	 *         {@code false} otherwise (including any internal exception)
	 */
	public boolean waitForTextAndClick(String targetText, int timeout, boolean fullRegion) {
		boolean found = false;
		try {
			int x = screenHolder.get().getX();
			int y = screenHolder.get().getY();
			int w = screenHolder.get().getW();
			int h = screenHolder.get().getH();

			if (fullRegion) {
				found = detectTextAndClick(new Region(x, y, w, h), targetText);
			} else {
				int half = w / 2;
				found = detectTextAndClick(new Region(x, y, half, h), targetText);
				if (!found) {
					found = detectTextAndClick(new Region(x + half, y, half, h), targetText);
				}
			}

			if (!found) LOGGER.error("Text '{}' not found.", targetText);
			else LOGGER.info("Text '{}' found and clicked.", targetText);

		} catch (Exception e) {
			LOGGER.error("OCR error in waitForTextAndClick: {}", e.getMessage());
		}
		return found;
	}

	/**
	 * One-shot OCR of the active region, then click the centre of the first
	 * match.
	 *
	 * <p>Captures the region once, sends the PNG to the PaddleOCR sidecar, and
	 * dispatches a click on the bounding-box centre when coordinates come back.
	 * No polling and no retry: if the text isn't there on the first pass the
	 * method returns {@code false}. Matching is case-insensitive via
	 * {@code String.contains} after sidecar-side normalisation.
	 *
	 * @param expectedText literal string to find and click
	 * @return {@code true} if OCR returned coordinates and the click was
	 *         dispatched, {@code false} on no match or any internal exception
	 */
	public boolean clickOnText(String expectedText) {
		try {
			Region zone = activeRegion();

			String tmpPath = Paths.get(ScreenOperationsManager.getProjectDir(), "ocr_" + System.currentTimeMillis() + ".png").toString();
			ScreenImage img = zone.getScreen().capture(zone);
			img.save(new File(tmpPath).getParent(), new File(tmpPath).getName());

			String json = PaddleOCRHttpClient.recognize(tmpPath);
			int[] coords = PaddleOCRHttpClient.findTextCoordinates(json, expectedText);
			new File(tmpPath).delete();

			if (coords != null) {
				int clickX = zone.getX() + coords[0] + coords[2] / 2;
				int clickY = zone.getY() + coords[1] + coords[3] / 2;
				LOGGER.info("FOUND: '{}'", expectedText);
				zone.click(new Location(clickX, clickY));
				return true;
			}

			return false;

		} catch (Exception e) {
			return false;
		}
	}

	/**
	 * Detects a pair of related texts on the same screen row, within a Y tolerance.
	 * Useful for table-row validation: a label and its associated value should appear
	 * roughly aligned vertically. Generates value variants (decimal separators, padded
	 * formats) to absorb OCR noise.
	 *
	 * @param label      anchor text (e.g. row label)
	 * @param value      paired value to find on the same row
	 * @param toleranceY max vertical pixel distance to consider as same row
	 * @return true if a matching pair is found within 10 seconds
	 */
	public boolean detectTextPairInActiveApp(String label, String value, double toleranceY) {
		long endTime = System.currentTimeMillis() + 10000;

		while (System.currentTimeMillis() < endTime) {
			String tmpPath = null;
			try {
				tmpPath = ScreenOperationsManager.getProjectDir() + "/ocr_pair_" + System.currentTimeMillis() + ".png";
				ScreenImage img = activeRegion().getScreen().capture(activeRegion());
				img.save(new File(tmpPath).getParent(), new File(tmpPath).getName());

				String json = PaddleOCRHttpClient.recognize(tmpPath);
				List<String> allTexts = PaddleOCRHttpClient.parseTextFromOCRResponse(json);
				LOGGER.debug("All OCR texts: {}", allTexts);

				List<String> variants = generateValueVariants(value);

				for (String variant : variants) {
					List<int[]> labelList = PaddleOCRHttpClient.findAllTextCoordinates(json, label);
					List<int[]> valueList = PaddleOCRHttpClient.findAllTextCoordinates(json, variant);
					if (labelList == null || valueList == null) continue;

					for (int[] l : labelList) {
						for (int[] v : valueList) {
							double deltaY = Math.abs(l[1] - v[1]);
							LOGGER.debug("dY: {} Y={} vs {} Y={} -> dY={} (tolerance={})",
									label, l[1], variant, v[1], deltaY, toleranceY);
							if (areValuesEquivalent(value, variant) && deltaY <= toleranceY) {
								LOGGER.info("Match: {} / {} (dY={})", label, variant, deltaY);
								return true;
							}
						}
					}
				}

				Thread.sleep(500);

			} catch (Exception e) {
				// keep retrying
			} finally {
				if (tmpPath != null) new File(tmpPath).delete();
			}
		}
		return false;
	}

	/**
	 * OCRs a caller-supplied region with local Tesseract and reports whether
	 * {@code targetText} appears.
	 *
	 * <p>Uses {@link OCR#readWords(Region, java.util.Map)} rather than the
	 * PaddleOCR sidecar — no network round trip, slightly less accurate.
	 * Matching is performed on text normalised by
	 * {@link com.oculix.framework.managers.ScreenOperationsManager#normalizeText(String)}.
	 * On the first match the recognised word's region is briefly highlighted
	 * before returning. Single pass, not polling.
	 *
	 * @param searchRegion region to OCR; a {@code null} argument logs an error
	 *                     and returns {@code false}
	 * @param targetText   literal string to look for, matched as
	 *                     {@code contains} after normalisation
	 * @return {@code true} on the first match, {@code false} when no candidate
	 *         word contained {@code targetText}; any thrown
	 *         {@link Throwable} is caught, logged, and converted to
	 *         {@code false}
	 */
	public boolean waitForTextInRegion(Region searchRegion, String targetText) {
		boolean found = false;
		try {
			if (searchRegion == null) {
				LOGGER.error("Invalid search region (null).");
				return false;
			}

			List<Match> words = OCR.readWords(searchRegion, ScreenOperationsManager.ocrOptions.getRawOptions());

			StringBuilder detectedTextLog = new StringBuilder("Texts detected this iteration: ");
			for (Match word : words) {
				detectedTextLog.append("'").append(word.getText()).append("' ");
			}
			LOGGER.debug(detectedTextLog.toString());

			for (Match word : words) {
				String normalizedWord = ScreenOperationsManager.normalizeText(word.getText());
				String normalizedTarget = ScreenOperationsManager.normalizeText(targetText);

				if (normalizedWord.contains(normalizedTarget)) {
					Rectangle box = word.getRect();
					Region textRegion = new Region(box.x, box.y, box.width, box.height);

					LOGGER.info("Text '{}' found in region: {}", targetText, textRegion);
					textRegion.highlight(0);
					found = true;
					return true;
				}
			}

			if (!found) {
				LOGGER.error("Text '{}' not found in: {}", targetText, searchRegion);
			}

		} catch (Throwable t) {
			LOGGER.error("OCR error while detecting text '{}' in region: {}", targetText, t.getMessage());
		}

		return found;
	}

	/**
	 * OCRs a caller-supplied region with local Tesseract and clicks the centre
	 * of the first matching word.
	 *
	 * <p>The acting counterpart of
	 * {@link #waitForTextInRegion(Region, String)}: same matching rules, same
	 * normalisation, but on success the method also dispatches
	 * {@link Region#click()} on the recognised word's bounding-box centre.
	 * Single pass, not polling.
	 *
	 * @param searchRegion region to OCR; a {@code null} argument logs an error
	 *                     and returns {@code false}
	 * @param targetText   literal string to find and click
	 * @return {@code true} if the text was found and a click was dispatched,
	 *         {@code false} otherwise; any thrown {@link Throwable} is caught,
	 *         logged, and converted to {@code false}
	 */
	public boolean detectTextAndClick(Region searchRegion, String targetText) {
		boolean found = false;
		try {
			if (searchRegion == null) {
				LOGGER.error("Invalid search region (null).");
				return false;
			}

			List<Match> words = OCR.readWords(searchRegion, ScreenOperationsManager.ocrOptions.getRawOptions());

			StringBuilder detectedTextLog = new StringBuilder("Texts detected this iteration: ");
			for (Match word : words) {
				detectedTextLog.append("'").append(word.getText()).append("' ");
			}
			LOGGER.debug(detectedTextLog.toString());

			for (Match word : words) {
				String normalizedWord = ScreenOperationsManager.normalizeText(word.getText());
				String normalizedTarget = ScreenOperationsManager.normalizeText(targetText);

				if (normalizedWord.contains(normalizedTarget)) {
					Rectangle box = word.getRect();
					Region textRegion = new Region(box.x, box.y, box.width, box.height);

					LOGGER.info("Text '{}' found in region: {}", targetText, textRegion);
					textRegion.highlight(0);

					textRegion.click();
					LOGGER.info("Click performed on text region.");

					found = true;
					return true;
				}
			}

			if (!found) {
				LOGGER.error("Text '{}' not found in: {}", targetText, searchRegion);
			}

		} catch (Throwable t) {
			LOGGER.error("OCR error while detecting text '{}' in region: {}", targetText, t.getMessage());
		}

		return found;
	}

	private Region activeRegion() {
		return ScreenOperationsConfig.isVNCModeStatic() ? screenHolder.get() : App.focusedWindow();
	}

	/**
	 * Generates plausible numeric variants of a value to absorb OCR noise
	 * (decimal separators, padded forms, cent-to-unit conversions).
	 */
	private List<String> generateValueVariants(String value) {
		List<String> variants = new ArrayList<>();
		String base = value.trim().replace("€", "").replace(" ", "");

		variants.add(base);

		if (!base.contains(",") && !base.contains(".")) {
			variants.add("0," + base);
			variants.add("0." + base);
			variants.add(base + ",00");
			variants.add(base + ".00");

			try {
				int cents = Integer.parseInt(base);
				if (cents >= 100) {
					String units = String.format("%.2f", cents / 100.0).replace(".", ",");
					variants.add(units);
					variants.add(units.replace(",", "."));
				}
			} catch (NumberFormatException e) {
				// not a number, ignore
			}
		}

		if (base.contains(",")) variants.add(base.replace(",", "."));
		if (base.contains(".")) variants.add(base.replace(".", ","));

		return variants.stream().distinct().collect(Collectors.toList());
	}

	private boolean areValuesEquivalent(String expected, String detected) {
		if (expected == null || detected == null) return false;

		try {
			String normExpected = expected.replace(",", ".").replaceAll("[^0-9.]", "");
			String normDetected = detected.replace(",", ".").replaceAll("[^0-9.]", "");

			if (normExpected.isEmpty() || normDetected.isEmpty()) return false;

			double valExpected = Double.parseDouble(normExpected);
			double valDetected = Double.parseDouble(normDetected);

			if (Math.abs(valExpected - valDetected) < 0.01) return true;
			if (Math.abs((valExpected / 100.0) - valDetected) < 0.01) return true;

			return false;

		} catch (Exception e) {
			LOGGER.warn("Value comparison failed: {}", e.getMessage());
			return false;
		}
	}
}
