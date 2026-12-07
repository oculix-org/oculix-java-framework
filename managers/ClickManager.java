package com.oculix.framework.managers;

import org.sikuli.script.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Handles click, double-click, hover and image-relative click operations
 * against the thread-local active {@link Region}.
 *
 * <p>Every method follows the same three-stage shape: resolve the active
 * region from the supplied {@link ThreadLocal}, locate (or compute) a target
 * inside it, and dispatch the click through the underlying OculiX engine.
 * The active region is whatever the current thread has set — a remote VNC
 * viewer rectangle, a sub-region of the desktop, or the primary screen as
 * fallback.</p>
 */
public class ClickManager {

	private static final Logger LOGGER = LoggerFactory.getLogger(ClickManager.class);

	private final ThreadLocal<Region> screenHolder;
	private final int highlightDelay;
	private final TypeManager typeManager;

	/**
	 * Creates a new ClickManager bound to a thread-local active region.
	 *
	 * @param screenHolder   the {@link ThreadLocal} that supplies the active
	 *                       {@link Region} on which every click is dispatched.
	 * @param highlightDelay duration in milliseconds for the pre-click
	 *                       highlight rectangle used by {@link #doubleClickOn}
	 *                       and {@link #clickNearImage}. Use {@code 0} to
	 *                       disable the highlight.
	 * @param typeManager    the {@link TypeManager} used by
	 *                       {@link #clickAndTypeNearImage} to type and submit
	 *                       once the target field has focus.
	 */
	public ClickManager(ThreadLocal<Region> screenHolder, int highlightDelay, TypeManager typeManager) {
		this.screenHolder = screenHolder;
		this.highlightDelay = highlightDelay;
		this.typeManager = typeManager;
	}

	/**
	 * Finds an image on the active region and single-clicks its centre.
	 *
	 * <p>This is the default click variant. It uses the engine's default
	 * similarity threshold and is the only overload of {@code clickOn} that
	 * rethrows on failure: any exception (including {@link FindFailed} when
	 * the image is not on screen) is wrapped in a {@link RuntimeException} and
	 * propagated.</p>
	 *
	 * @param imagePath path to the PNG sprite. Resolved relative to the
	 *                  project's image base directory, or as an absolute path
	 *                  if it starts with {@code /} or a drive letter.
	 * @throws RuntimeException wrapping any underlying exception thrown by the
	 *                          engine, including {@link FindFailed} when the
	 *                          image cannot be located at the default
	 *                          similarity threshold.
	 */
	public void clickOn(String imagePath) {
		try {
			Pattern pattern = new Pattern(imagePath);
			screenHolder.get().click(pattern);
			LOGGER.info("Click succeeded on: {}", imagePath);
		} catch (Exception e) {
			LOGGER.error("Error while clicking on {}: {}", imagePath, e.getMessage());
			throw new RuntimeException(e);
		}
	}

	/**
	 * Finds an image with an explicit similarity threshold and single-clicks
	 * its centre.
	 *
	 * <p>Unlike {@link #clickOn(String)}, this overload <strong>logs and
	 * returns</strong> on {@link FindFailed} instead of rethrowing. Use it
	 * when a target's appearance varies subtly between runs and a stricter
	 * failure semantic is not required.</p>
	 *
	 * @param imagePath  path to the PNG sprite. Same resolution rules as
	 *                   {@link #clickOn(String)}.
	 * @param similarity match threshold in {@code [0.0, 1.0]}. Practical
	 *                   range: {@code 0.70} forgiving, {@code 0.90} strict,
	 *                   {@code 0.95} paranoid.
	 */
	public void clickOn(String imagePath, double similarity) {
		try {
			Pattern pattern = new Pattern(imagePath).similar(similarity);
			screenHolder.get().click(pattern);
			LOGGER.info("Clicked on {} with similarity {}", imagePath, similarity);
		} catch (FindFailed e) {
			LOGGER.error("Image not found with {} similarity: {}", similarity, imagePath);
		}
	}

	/**
	 * Finds an image, highlights the match for {@code highlightDelay}
	 * milliseconds, then double-clicks its centre.
	 *
	 * <p>Useful for list-row activation, file-open gestures, expand-collapse
	 * toggles — anything where the application semantics distinguish a single
	 * click from a double. On {@link FindFailed}, logs the miss and returns
	 * without throwing.</p>
	 *
	 * @param imagePath path to the PNG sprite. Same resolution rules as
	 *                  {@link #clickOn(String)}.
	 */
	public void doubleClickOn(String imagePath) {
		try {
			Pattern pattern = new Pattern(imagePath);
			screenHolder.get().find(pattern).highlight(highlightDelay);
			screenHolder.get().doubleClick(pattern);
			LOGGER.info("Double-clicked on: {}", imagePath);
		} catch (FindFailed e) {
			LOGGER.error("Image not found: {}", imagePath);
		}
	}

	/**
	 * Waits up to five seconds for the image to appear, then parks the cursor
	 * over its centre.
	 *
	 * <p>After the move, the method sleeps for half a second to let tooltips,
	 * dropdowns, or hover-state styles render before the next call. The
	 * internal {@code wait(pattern, 5)} is not configurable from the call
	 * site; for a longer pre-hover wait, schedule a {@code waitForElement}
	 * first and then call this method. On {@link FindFailed}, logs at WARN
	 * level and returns without throwing.</p>
	 *
	 * @param imagePath path to the PNG sprite. Same resolution rules as
	 *                  {@link #clickOn(String)}.
	 */
	public void hoverOn(String imagePath) {
		try {
			Pattern pattern = new Pattern(imagePath);
			screenHolder.get().wait(pattern, 5);
			screenHolder.get().hover(pattern);
			LOGGER.info("Hover succeeded on: {}", imagePath);
			screenHolder.get().wait(new Region(0, 0, 1, 1), 0.5);
		} catch (FindFailed e) {
			LOGGER.warn("Hover failed, element not found: {}", imagePath);
		}
	}

	/**
	 * Clicks the conventional close/X corner of the active region.
	 *
	 * <p>The target is computed as {@code (regionX + regionW - 55, regionY + 20)},
	 * an offset tuned for standard window-decoration chrome (roughly a
	 * 50-pixel-wide close button, 40-pixel-tall title bar). Applications with
	 * non-standard chrome — borderless windows, custom title bars — will
	 * miss; for such targets, capture a close-icon sprite and use
	 * {@link #clickOn(String)} instead.</p>
	 *
	 * <p>The method name is historical: it does <strong>not</strong> take an
	 * image argument. It clicks the active {@link Region}'s top-right corner,
	 * full stop.</p>
	 *
	 * @return always {@code true} if the call returned normally. The boolean
	 *         signature exists for symmetry with the other return-bearing
	 *         methods in this Manager.
	 * @throws Exception declared but the body does not actually throw. The
	 *                   {@code throws} clause is a vestige of an older
	 *                   VNC-aware implementation.
	 */
	public boolean clickTopRightOfImage() throws Exception {
		int xTarget = screenHolder.get().getX() + screenHolder.get().getW() - 55;
		int yTarget = screenHolder.get().getY() + 20;
		// VNCRefreshRegion.click() already delegates to vnc.click() — VNCScreen cast is unnecessary and invalid
		screenHolder.get().click(new Location(xTarget, yTarget));
		LOGGER.info("Clicked top-right corner.");
		return true;
	}

	/**
	 * Finds an anchor image, builds a strip of width or height {@code offset}
	 * on one of its four sides, then double-clicks the centre of that strip.
	 *
	 * <p>The strip is highlighted briefly before the click. This is the
	 * workhorse for <em>"click the input field next to the label"</em> — a
	 * common pattern when the field itself has no stable sprite but its
	 * label does. Note that the method dispatches a {@code doubleClick},
	 * not a single click; in a text input this selects the word under the
	 * cursor.</p>
	 *
	 * @param imagePath  path to the anchor PNG sprite. Same resolution rules
	 *                   as {@link #clickOn(String)}.
	 * @param similarity match threshold for the anchor, in {@code [0.0, 1.0]}.
	 *                   The anchor only needs to be approximately right
	 *                   because the actual click target is computed
	 *                   geometrically from its bounds.
	 * @param offset     distance in pixels from the anchor edge to the far
	 *                   edge of the click strip. Also doubles as the strip's
	 *                   width (for {@code left}/{@code right}) or height
	 *                   (for {@code up}/{@code down}).
	 * @param direction  one of {@code "left"}, {@code "right"}, {@code "up"},
	 *                   {@code "down"} (case-insensitive). Any other value
	 *                   logs an error and returns {@code false}.
	 * @return {@code true} if the anchor was found, the direction parsed, and
	 *         the click was dispatched; {@code false} on any failure (anchor
	 *         missing, invalid direction, engine error).
	 */
	public boolean clickNearImage(String imagePath, double similarity, int offset, String direction) {
		try {
			Pattern pattern = new Pattern(imagePath).similar(similarity);
			Match imageMatch = screenHolder.get().find(pattern);

			if (imageMatch == null) {
				LOGGER.error("Image not found: {}", imagePath);
				return false;
			}

			int x = imageMatch.getX();
			int y = imageMatch.getY();
			int w = imageMatch.getW();
			int h = imageMatch.getH();

			int regionX = x, regionY = y, regionW = w, regionH = h;

			switch (direction.toLowerCase()) {
			case "left":
				regionX = x - offset;
				regionW = offset;
				break;
			case "right":
				regionX = x + w;
				regionW = offset;
				break;
			case "up":
				regionY = y - offset;
				regionH = offset;
				break;
			case "down":
				regionY = y + h;
				regionH = offset;
				break;
			default:
				LOGGER.error("Invalid direction: {}", direction);
				return false;
			}

			Region targetRegion = new Region(regionX, regionY, regionW, regionH);
			targetRegion.highlight(highlightDelay);

			Location center = targetRegion.getCenter();
			screenHolder.get().doubleClick(center);
			LOGGER.info("Clicked {} of image: {}", direction, imagePath);
			return true;

		} catch (Exception e) {
			LOGGER.error("Error in clickNearImage: {}", e.getMessage());
			return false;
		}
	}

	/**
	 * Focuses a field located relative to an anchor image, types the supplied
	 * text, and presses Enter.
	 *
	 * <p>Chains {@link #clickNearImage} with
	 * {@link TypeManager#typeTextWithEnter}. Built for label-anchored form
	 * fields where every field follows the pattern: click, type, submit.
	 * If the anchor cannot be found or the direction is invalid, the typing
	 * step is skipped and the method returns {@code false} — no orphan
	 * keystrokes end up in the test log.</p>
	 *
	 * @param imagePath  path to the anchor PNG sprite. Same as
	 *                   {@link #clickNearImage}.
	 * @param text       the literal string to type after focusing the field.
	 *                   Followed by an Enter keypress courtesy of
	 *                   {@link TypeManager#typeTextWithEnter}.
	 * @param similarity anchor match threshold, in {@code [0.0, 1.0]}. See
	 *                   {@link #clickNearImage}.
	 * @param offset     pixel distance from the anchor edge to the click
	 *                   strip's far edge.
	 * @param direction  one of {@code "left"}, {@code "right"}, {@code "up"},
	 *                   {@code "down"} (case-insensitive).
	 * @return {@code true} if both the click and the typing dispatched;
	 *         {@code false} if the anchor was not found or the direction was
	 *         invalid.
	 */
	public boolean clickAndTypeNearImage(String imagePath, String text, double similarity, int offset, String direction) {
		boolean clicked = clickNearImage(imagePath, similarity, offset, direction);
		if (clicked) {
			typeManager.typeTextWithEnter(text);
			return true;
		}
		return false;
	}

	/**
	 * Clicks the geometric centre of the active {@link Region}.
	 *
	 * <p>No image search, no waiting. Used to dismiss modal dialogs that
	 * capture a click anywhere on their background, to focus a window before
	 * sending keys, or as a deliberate no-op click during instrumentation.
	 * On internal exception, logs at WARN level and returns without
	 * throwing.</p>
	 *
	 * @throws Exception declared on the signature but the body catches
	 *                   everything and logs. The {@code throws} clause is a
	 *                   vestige; in practice this method never propagates an
	 *                   exception.
	 */
	public void clickOnWindowCenter() throws Exception {
		try {
			Location center = screenHolder.get().getCenter();
			screenHolder.get().click(center);
			LOGGER.info("Clicked at screen center: {}", center);
		} catch (Exception e) {
			LOGGER.warn("Center click failed: {}", e.getMessage());
		}
	}

	private boolean isVNCMode() {
		return ScreenOperationsConfig.isVNCModeStatic();
	}
}
