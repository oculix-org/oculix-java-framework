package com.oculix.framework.managers;

import org.sikuli.basics.Settings;
import org.sikuli.script.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

import com.oculix.framework.config.ScreenOperationsConfig;

/**
 * Handles region-related operations: search, validation, scrolling, text extraction.
 */
public class RegionManager {

	private static final Logger LOGGER = LoggerFactory.getLogger(RegionManager.class);

	private final ThreadLocal<Region> screenHolder;
	private final int highlightDelay;
	private final WaitManager waitManager;
	private final OCRManager ocrManager;

	/**
	 * Creates a new {@code RegionManager}.
	 *
	 * @param screenHolder thread-local screen reference shared across managers.
	 * @param highlightDelay delay in seconds used by visual highlights of matched regions.
	 * @param waitManager wait helper used to delegate image-presence checks.
	 * @param ocrManager OCR helper used to delegate text-in-region detection.
	 */
	public RegionManager(ThreadLocal<Region> screenHolder, int highlightDelay, WaitManager waitManager, OCRManager ocrManager) {
		this.screenHolder = screenHolder;
		this.highlightDelay = highlightDelay;
		this.waitManager = waitManager;
		this.ocrManager = ocrManager;
	}

	/**
	 * Locates a region positioned directly beneath a reference image.
	 *
	 * <p>The reference image is searched with a five-second wait; once found, the
	 * returned region has the same X and width as the image, sits flush below it,
	 * and extends downward by the requested height.</p>
	 *
	 * @param imagePath path of the reference image.
	 * @param height height in pixels of the region to build beneath the image.
	 * @return the region below the image, or {@code null} if the image cannot be located.
	 */
	public Region findRegionBelow(String imagePath, int height) {
		if (waitManager.waitForElement(imagePath, 5)) {
			try {
				Region imageRegion = screenHolder.get().find(imagePath);
				return new Region(imageRegion.getX(), imageRegion.getY() + imageRegion.getH(), imageRegion.getW(),
						height);
			} catch (Exception e) {
				LOGGER.error("Error while locating region below image: {}", e.getMessage());
			}
		} else {
			LOGGER.error("Image not found: {}", imagePath);
		}
		return null;
	}

	/**
	 * Locates and validates a region beneath a reference image.
	 *
	 * <p>Delegates to {@link #findRegionBelow(String, int)} and logs the supplied
	 * error message when the lookup fails.</p>
	 *
	 * @param imagePath path of the reference image.
	 * @param errorMessage message logged when the region cannot be resolved.
	 * @param height height in pixels of the region to build beneath the image.
	 * @return the region below the image, or {@code null} if the image cannot be located.
	 */
	public Region validateRegion(String imagePath, String errorMessage, int height) {
		Region region = findRegionBelow(imagePath, height);
		if (region == null) {
			LOGGER.error(errorMessage);
		}
		return region;
	}

	/**
	 * Scrolls within a scrollable area to bring a target image into view.
	 *
	 * <p>The reference image anchors the scrollable region. The method then
	 * scrolls in the requested direction up to {@code maxAttempts} times, checking
	 * after each step whether the target image appears with at least 0.90
	 * similarity. Vertical directions use the mouse wheel; horizontal directions
	 * use drag-drop gestures.</p>
	 *
	 * @param referenceImagePath path of the image that anchors the scrollable region.
	 * @param targetImagePath path of the image to bring into view.
	 * @param scrollDistance horizontal drag distance in pixels (used for LEFT/RIGHT).
	 * @param maxAttempts maximum number of scroll iterations before giving up.
	 * @param direction scroll direction: {@code "UP"}, {@code "DOWN"}, {@code "LEFT"} or {@code "RIGHT"}.
	 * @return {@code true} if the target image was found, {@code false} otherwise.
	 */
	public boolean performScrollAndFind(String referenceImagePath, String targetImagePath,
			int scrollDistance, int maxAttempts, String direction) {
		try {
			Match referenceMatch = screenHolder.get().find(new Pattern(referenceImagePath));
			Region region = new Region(referenceMatch.x, referenceMatch.y, referenceMatch.w, referenceMatch.h);

			for (int i = 0; i < maxAttempts; i++) {
				if (waitManager.waitForElementWithSimilarity(targetImagePath, 5, 0.90)) {
					LOGGER.info("Image found: {} after {} scroll(s).", targetImagePath, i);
					return true;
				}

				setFastDragDelays();
				Thread.sleep(500);
				switch (direction.toUpperCase()) {
				case "UP":
					region.hover(region.getCenter());
					region.wheel(Mouse.WHEEL_UP, 20);
					break;
				case "DOWN":
					region.hover(region.getCenter());
					region.wheel(Mouse.WHEEL_DOWN, 20);
					break;
				case "LEFT":
					region.highlight(highlightDelay).dragDrop(region.getCenter().left(scrollDistance), region.getCenter().right(scrollDistance));
					break;
				case "RIGHT":
					region.highlight(highlightDelay).dragDrop(region.getCenter().right(scrollDistance), region.getCenter().left(scrollDistance));
					break;
				default:
					LOGGER.error("Invalid direction: {}", direction);
					return false;
				}
			}

		} catch (FindFailed | InterruptedException e) {
			LOGGER.error("Scroll failed: {}", e.getMessage());
		}

		LOGGER.error("Image not found after {} scrolls: {}", maxAttempts, targetImagePath);
		return false;
	}

	/**
	 * Scrolls downward within a scrollable area to bring a target image into view.
	 *
	 * <p>The reference image anchors the scrollable region. Each iteration first
	 * checks whether the target image is present with 0.99 similarity, then drags
	 * the region upward to simulate a downward scroll.</p>
	 *
	 * @param referenceImagePath path of the image that anchors the scrollable region.
	 * @param targetImagePath path of the image to bring into view.
	 * @param scrollDistance drag distance in pixels applied at each scroll step.
	 * @param maxAttempts maximum number of scroll iterations before giving up.
	 * @return {@code true} if the target image was found, {@code false} otherwise.
	 */
	public boolean performScrollAndFind(String referenceImagePath, String targetImagePath, int scrollDistance,
			int maxAttempts) {
		try {
			Match referenceMatch = screenHolder.get().find(new Pattern(referenceImagePath));
			if (referenceMatch == null) {
				LOGGER.error("Reference image not found: {}", referenceImagePath);
				return false;
			}
			Region region = new Region(referenceMatch.x, referenceMatch.y, referenceMatch.w, referenceMatch.h);

			for (int i = 0; i < maxAttempts; i++) {
				if (region.exists(new Pattern(targetImagePath).similar(0.99), 0.5) != null) {
					LOGGER.info("Target image found: {}", targetImagePath);
					return true;
				}
				setFastDragDelays();
				region.dragDrop(region.getCenter().below(scrollDistance), region.getCenter().above(scrollDistance));
				Thread.sleep(300);
			}
		} catch (FindFailed e) {
			LOGGER.error("Reference or target image not found: {}", e.getMessage());
		} catch (InterruptedException e) {
			LOGGER.error("Interrupted during scroll: {}", e.getMessage());
			Thread.currentThread().interrupt();
		}

		LOGGER.error("Image not found after {} scrolls: {}", maxAttempts, targetImagePath);
		return false;
	}

	/**
	 * Scrolls within a scrollable area to bring a target text into view, using OCR.
	 *
	 * <p>The reference image anchors the scrollable region. Each iteration runs
	 * OCR on that region and looks for the target text; when missing, the region
	 * is dragged upward to simulate a downward scroll. The region is highlighted
	 * once the text is found.</p>
	 *
	 * @param referenceImagePath path of the image that anchors the scrollable region.
	 * @param targetText text to look for via OCR.
	 * @param scrollDistance drag distance in pixels applied at each scroll step.
	 * @param maxAttempts maximum number of scroll iterations before giving up.
	 * @return {@code true} if the text was found, {@code false} otherwise.
	 */
	public boolean performScrollAndFindText(String referenceImagePath, String targetText, int scrollDistance,
			int maxAttempts) {
		try {
			Match referenceMatch = screenHolder.get().find(new Pattern(referenceImagePath));
			Region scrollableRegion = new Region(referenceMatch.x, referenceMatch.y, referenceMatch.w, referenceMatch.h);
			Region ocrRegion = scrollableRegion;

			for (int i = 0; i < maxAttempts; i++) {
				if (ocrManager.waitForTextInRegion(ocrRegion, targetText)) {
					LOGGER.info("Text found after scroll: {}", targetText);
					ocrRegion.highlight(highlightDelay);
					return true;
				}
				setFastDragDelays();
				scrollableRegion.dragDrop(scrollableRegion.getCenter().below(scrollDistance),
						scrollableRegion.getCenter().above(scrollDistance));
				Thread.sleep(300);
			}
		} catch (FindFailed | InterruptedException e) {
			LOGGER.error("Scrolling and text search failed: {}", e.getMessage());
		}

		LOGGER.error("Text '{}' not found after scrolling.", targetText);
		return false;
	}

	/**
	 * Performs a vertical touch-style scroll inside the active region.
	 *
	 * <p>The gesture starts at a point located horizontally at
	 * {@code xRatioFromLeft} of the region width and vertically at its middle.
	 * The drag length is computed as {@code scrollRatio} of the region height
	 * and applied upward or downward depending on {@code directionUp}.</p>
	 *
	 * @param xRatioFromLeft horizontal start position as a ratio of the region width (0.0 - 1.0).
	 * @param scrollRatio drag length as a ratio of the region height (0.0 - 1.0).
	 * @param directionUp {@code true} to scroll upward, {@code false} to scroll downward.
	 */
	public void scrollVerticallyFromLeft(double xRatioFromLeft, double scrollRatio, boolean directionUp) {
		Region appRegion = activeRegion();

		int startX = appRegion.getX() + (int)(appRegion.getW() * xRatioFromLeft);
		int startY = appRegion.getY() + (appRegion.getH() / 2);
		Location startPoint = new Location(startX, startY);

		int offset = (int)(appRegion.getH() * scrollRatio);
		int endY = directionUp ? startY - offset : startY + offset;
		Location endPoint = new Location(startX, endY);

		try {
			appRegion.dragDrop(startPoint, endPoint);
			Thread.sleep(500);
		} catch (Exception e) {
			LOGGER.error("Vertical scroll failed: {}", e.getMessage());
		}
	}

	/**
	 * Extracts text located to the left of a reference image using Tesseract OCR.
	 *
	 * <p>The reference image is located with the supplied similarity threshold,
	 * then a region of width {@code marginX - 20} sitting to its left is read
	 * word by word. The OCR page-segmentation mode is temporarily switched to
	 * single-block (PSM 6) for this call and restored to sparse-text (PSM 11)
	 * afterwards.</p>
	 *
	 * @param imagePath path of the reference image.
	 * @param similarity similarity threshold used to locate the reference image (0.0 - 1.0).
	 * @param marginX horizontal margin in pixels used to size the OCR region to the left of the image.
	 * @return the OCR text joined with single spaces, or {@code "Image not found"} when the image cannot be located.
	 * @throws FindFailed if the reference image cannot be matched on screen.
	 */
	public String extractTextNearImage(String imagePath, double similarity, int marginX) throws FindFailed {
		Pattern imagePattern = new Pattern(imagePath).similar(similarity);
		Match imageMatch = screenHolder.get().find(imagePattern);

		if (imageMatch != null) {
			Region regionNearImage = new Region(imageMatch.x - marginX,
					imageMatch.y, marginX - 20,
					imageMatch.h);

			ScreenOperationsManager.ocrOptions.setPsm(6);
			List<Match> words = OCR.readWords(regionNearImage, ScreenOperationsManager.ocrOptions.getRawOptions());
			ScreenOperationsManager.ocrOptions.setPsm(11);

			StringBuilder sb = new StringBuilder();
			if (words != null && !words.isEmpty()) {
				for (Match word : words) {
					sb.append(word.getText()).append(" ");
				}
			} else {
				LOGGER.debug("No word detected in OCR region.");
			}
			String ocrText = sb.toString().trim();
			LOGGER.debug("OCR word-by-word text in region: {}", ocrText);
			return ocrText;
		} else {
			return "Image not found";
		}
	}

	/**
	 * Clicks on a table cell located by the intersection of a row label and a column header, using OCR.
	 *
	 * <p>Robust navigation in graphical tables when several tables share similar
	 * headers. The {@code uniqueColumn} acts as a vertical anchor: it must appear
	 * only once in the active region. The target column header is then matched
	 * on the same baseline (Y delta within 5 px) and the row is matched by a
	 * case-insensitive {@code contains} on {@code rowIdentifierText}. The click
	 * lands at the centre of the resulting cell.</p>
	 *
	 * @param uniqueColumn exact text of a column header that appears once in the active region (vertical anchor).
	 * @param rowIdentifierText partial or full text identifying the target row (case-insensitive {@code contains} match).
	 * @param columnHeaderText exact text of the target column header, aligned with the anchor.
	 * @return {@code true} if the click was performed, {@code false} when the anchor, column or row could not be located.
	 */
	public boolean clickOnInputByRowAndColumn(String uniqueColumn, String rowIdentifierText, String columnHeaderText) {
		try {
			Region currentWindow = activeRegion();
			List<Match> words = OCR.readWords(currentWindow);

			Match anchorHeader = null, targetHeader = null, row = null;

			for (Match word : words) {
				if (uniqueColumn.equalsIgnoreCase(word.getText())) {
					anchorHeader = word;
					break;
				}
			}
			if (anchorHeader == null) return false;

			for (Match word : words) {
				if (columnHeaderText.equalsIgnoreCase(word.getText())
						&& Math.abs(word.getY() - anchorHeader.getY()) <= 5) {
					targetHeader = word;
					break;
				}
			}
			if (targetHeader == null) return false;

			for (Match word : words) {
				if (word.getText().toLowerCase().contains(rowIdentifierText.toLowerCase())) {
					row = word;
					break;
				}
			}
			if (row == null) return false;

			int clickX = currentWindow.getX() + targetHeader.getX() + targetHeader.getW() / 2;
			int clickY = currentWindow.getY() + row.getY() + row.getH() / 2;

			new Region(clickX, clickY, 1, 1).click();
			return true;
		} catch (Exception e) {
			LOGGER.warn("OCR click failed: {}", e.getMessage());
			return false;
		}
	}

	private Region activeRegion() {
		return ScreenOperationsConfig.isVNCModeStatic() ? screenHolder.get() : App.focusedWindow();
	}

	private void setFastDragDelays() {
		Settings.DelayBeforeMouseDown = 0.2;
		Settings.DelayBeforeDrag = 0.2;
		Settings.DelayBeforeDrop = 0.2;
		LOGGER.info("Fast drag/drop delays applied.");
	}
}
