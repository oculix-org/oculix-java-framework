package com.oculix.framework.managers;

import org.sikuli.basics.Settings;
import org.sikuli.script.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.PrintStream;

/**
 * Handles all keyboard input operations: typing, paste, special keys.
 */
public class TypeManager {

	private static final Logger LOGGER = LoggerFactory.getLogger(TypeManager.class);

	private final ThreadLocal<Region> screenHolder;

	/**
	 * Creates a new {@code TypeManager} bound to the given per-thread region holder.
	 *
	 * <p>The holder is owned by the parent {@code ScreenOperationsConfig} and resolved
	 * fresh on every call, so the same {@code TypeManager} instance is safe to use
	 * across parallel sessions.
	 *
	 * @param screenHolder the {@link ThreadLocal} that resolves to the active {@link Region}
	 *                     targeted by every keystroke
	 */
	public TypeManager(ThreadLocal<Region> screenHolder) {
		this.screenHolder = screenHolder;
	}

	/**
	 * Types the given text into whatever element currently holds keyboard focus.
	 *
	 * <p>Delegates to {@link Region#type(String)} on the active region and paces
	 * the keystrokes with a 1 s pre-sleep and a post-sleep of at least 300 ms per
	 * character. Focus is the caller's responsibility — pair this call with a
	 * preceding click on the target field. ASCII and most Latin-1 characters work
	 * reliably; for accented characters, CJK, or emoji prefer {@link #pasteText(String)}.
	 *
	 * <p>Exceptions raised by the underlying engine are caught and logged at
	 * {@code ERROR} level; this method does not throw on failure.
	 *
	 * @param text the literal characters to type into the focused field
	 */
	public void typeText(String text) {
		try {
			executeWithSilencedLogs(() -> {
				try { Thread.sleep(1000); } catch (InterruptedException e) { throw new RuntimeException(e); }
				screenHolder.get().type(text);
				try { Thread.sleep(Math.max(300, text.length() * 300)); } catch (InterruptedException e) { throw new RuntimeException(e); }
			});
			LOGGER.info("Typed text: {}", text);
		} catch (Exception e) {
			LOGGER.error("Failed to type text: {}", e.getMessage());
		}
	}

	/**
	 * Types the given text into the focused field and then presses {@code Enter}.
	 *
	 * <p>Use this for forms that submit on {@code Enter} (search bars, single-field
	 * login dialogs, command prompts). A 500 ms pre-sleep and a 1 s post-sleep
	 * give the target application time to process the submission before the next
	 * test action runs. If {@code text} is {@code null} or empty, only the
	 * {@code Enter} key is sent.
	 *
	 * <p>The current value of {@link Settings#TypeDelay} is captured on entry and
	 * restored in a {@code finally} block, so global delay tweaks are never leaked.
	 *
	 * @param text the characters to type before the {@code Enter} press; may be
	 *             {@code null} or empty to send only {@code Enter}
	 * @throws RuntimeException if the underlying {@link Region#type(String)} call fails
	 */
	public void typeTextWithEnter(String text) {
		double previousTypeDelay = Settings.TypeDelay;
		try { Thread.sleep(500); } catch (InterruptedException e) { throw new RuntimeException(e); }

		try {
			if (text != null && !text.isEmpty()) {
				typeText(text);
			} else {
				LOGGER.info("No text to type, sending ENTER only.");
			}
			screenHolder.get().type(Key.ENTER);
			LOGGER.info("ENTER key sent.");
		} catch (Exception e) {
			throw new RuntimeException(e);
		} finally {
			Settings.TypeDelay = previousTypeDelay;
		}
		try {
			Thread.sleep(1000);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	/**
	 * Pastes the given text into the focused field via the system clipboard.
	 *
	 * <p>Sets the OS clipboard to {@code text}, then synthesises the platform's
	 * paste shortcut ({@code Ctrl+V} on Windows/Linux, {@code Cmd+V} on macOS)
	 * against the active region. The whole string lands in a single event, with
	 * no per-keystroke pacing — making this the right call for long strings,
	 * accented characters, emoji, and any input where {@link #typeText(String)}
	 * would be garbled by the host's keyboard layout.
	 *
	 * <p>Exceptions raised by the underlying engine are caught and logged at
	 * {@code ERROR} level; this method does not throw on failure. The clipboard
	 * is left containing {@code text} after the call.
	 *
	 * @param text the characters to put on the clipboard and paste into the focused field
	 */
	public void pasteText(String text) {
		try {
			executeWithSilencedLogs(() -> {
				screenHolder.get().paste(text);
			});
			LOGGER.info("Pasted text: {}", text);
		} catch (Exception e) {
			LOGGER.error("Failed to paste text: {}", e.getMessage());
		}
	}

	/**
	 * Locates a field on screen by image, focuses it, and types the given text into it.
	 *
	 * <p>Delegates to {@link Region#type(Pattern, String)}, which performs the find,
	 * the click and the typing in a single engine call — collapsing the usual
	 * "click the field, then type" pattern into one line of test code. Per-keystroke
	 * delay is forced to {@code 0} for this call, since the find step already
	 * dominates the latency.
	 *
	 * <p>On {@link FindFailed}, an {@code ERROR} line is logged with the image path
	 * and the method returns silently — no exception escapes. If you need a hard
	 * fail when the field is absent, follow with an explicit wait assertion.
	 *
	 * @param imagePath the path to the sprite identifying the target field
	 * @param text      the characters to type once the field has been located
	 */
	public void insertText(String imagePath, String text) {
		try {
			executeWithSilencedLogs(() -> {
				try {
					Settings.TypeDelay = 0;
					screenHolder.get().type(new Pattern(imagePath), text);
				} catch (FindFailed e) {
					throw new RuntimeException(e);
				}
			});
			LOGGER.info("Entered text '{}' in: {}", text, imagePath);
		} catch (RuntimeException e) {
			LOGGER.error("Image not found: {}", imagePath);
		}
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
