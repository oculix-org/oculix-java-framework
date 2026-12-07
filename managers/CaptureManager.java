package com.oculix.framework.managers;

import org.sikuli.script.Region;
import org.sikuli.script.Screen;
import org.sikuli.script.ScreenImage;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageOutputStream;
import javax.swing.BorderFactory;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;

/**
 * <h1>CaptureManager — the capture toolkit you wish JUnit shipped with</h1>
 *
 * <p>Eleven methods plus a {@link TestRecorder} inner class. Everything around
 * "save the screen to a file" — overlays, sequences, base64 embedding, error
 * forensics, and a screen recorder that ships with playback acceleration
 * because nobody wants to watch their own test in real time.
 *
 * <p>Thread-safe via {@link ThreadLocal} {@code screenHolder} — your concurrent
 * tests won't fight like the Avengers. Zero external dependencies: PNG via
 * {@code javax.imageio}, animated GIF via the same with a sprinkle of
 * metadata gymnastics, popups via Swing. Stays inside the JDK on purpose.
 *
 * <h2>Methods</h2>
 * <ol>
 *   <li>{@link #captureFullScreen(String)} — every monitor in one PNG</li>
 *   <li>{@link #captureRegion(Region, String)} — the original sin from which all other captures descend</li>
 *   <li>{@link #captureWithHighlight(Region, String)} — where the matcher looked</li>
 *   <li>{@link #captureWithCrosshair(Region, int, int, String)} — X marks the spot</li>
 *   <li>{@link #captureWithAnnotation(Region, String, String)} — label baked into the image, vintage Polaroid style</li>
 *   <li>{@link #captureUntilStable(Region, int, int, String)} — patience, grasshopper</li>
 *   <li>{@link #captureToBase64(Region)} — PNG → base64 for HTML reports</li>
 *   <li>{@link #captureOnError(Throwable, String)} — the post-mortem your future self will thank you for</li>
 *   <li>{@link #startRecording(Region)} — TestRecorder with Thames Mode playback</li>
 *   <li>{@link #showAutoClosingPopup(String, int)} — closes itself, unlike that Windows update notification</li>
 *   <li>{@link #showCountdownPopup(String, int)} — the only timer that ever shipped on time</li>
 * </ol>
 *
 * <h2>Future extension</h2>
 * <p>The {@link TestRecorder} will accept arbitrary {@code VideoSource}
 * implementations (webcam, IP cam, MP4 file) in a future release — same
 * Thames Mode output. <em>"Upload your video, get a Benny Hill GIF"</em>
 * is a 2027 feature.
 */
public class CaptureManager {

	private static final DateTimeFormatter TS =
			DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS");

	private final ThreadLocal<Region> screenHolder;

	/**
	 * Creates a CaptureManager bound to a thread-local active region.
	 *
	 * <p>The same {@code screenHolder} is typically shared with the rest of the
	 * manager family so that every thread reads and writes its own active
	 * region without lock contention.
	 *
	 * @param screenHolder per-thread active region used as the default capture
	 *                     target whenever a method receives a null region.
	 */
	public CaptureManager(ThreadLocal<Region> screenHolder) {
		this.screenHolder = screenHolder;
	}

	// ═══════════════════════════════════════════════════════════════════════
	// 1. Full-screen capture
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Captures every connected monitor into a single PNG (left-to-right
	 * composition). Useful when the bug doesn't know which display it's on
	 * and you don't want to play "find the broken pixel" across three monitors.
	 *
	 * @param savePath destination directory for the {@code capture_*.png} file.
	 * @return absolute path of the saved file, or null on failure.
	 */
	public String captureFullScreen(String savePath) {
		Region union = unionAllScreens();
		return captureRegion(union, savePath);
	}

	// ═══════════════════════════════════════════════════════════════════════
	// 2. Region capture — the base method
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Captures {@code region} into {@code savePath/capture_<timestamp>.png}.
	 * The original sin from which all other captures descend — every other
	 * method in this class is a flavored remix of this one.
	 *
	 * <p>If {@code region} is null, falls back to {@code screenHolder.get()}.
	 *
	 * @param region   region to capture, or null to use the thread-local active region.
	 * @param savePath destination directory for the PNG file (created if missing).
	 * @return absolute path of the saved file, or null on failure.
	 */
	public String captureRegion(Region region, String savePath) {
		Region r = region != null ? region : screenHolder.get();
		String name = "capture_" + timestamp() + ".png";
		try {
			ensureDir(savePath);
			ScreenImage img = r.getScreen().capture(r);
			img.save(savePath, name);
			return new File(savePath, name).getAbsolutePath();
		} catch (Exception e) {
			System.err.println("[CaptureManager] captureRegion failed: " + e.getMessage());
			return null;
		}
	}

	// ═══════════════════════════════════════════════════════════════════════
	// 3. Capture with red-rectangle highlight overlay
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Captures the active screen and draws a red rectangle over {@code region}.
	 * Shows the reader exactly where the matcher looked — for the Sherlock
	 * in you debugging a {@code FindFailed} on a Sunday night.
	 *
	 * <p>4-pixel border, 25% semi-transparent red fill for unambiguous reading
	 * even on dark themes.
	 *
	 * @param region   region to outline, in screen coordinates.
	 * @param savePath destination directory for the {@code highlight_*.png} file.
	 * @return absolute path of the saved file, or null on failure.
	 */
	public String captureWithHighlight(Region region, String savePath) {
		try {
			Region active = screenHolder.get();
			BufferedImage img = grab(active);
			Graphics2D g = img.createGraphics();
			g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
			int rx = region.x - active.x;
			int ry = region.y - active.y;
			g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.25f));
			g.setColor(Color.RED);
			g.fillRect(rx, ry, region.w, region.h);
			g.setComposite(AlphaComposite.SrcOver);
			g.setStroke(new BasicStroke(4f));
			g.drawRect(rx, ry, region.w, region.h);
			g.dispose();
			return savePng(img, savePath, "highlight_" + timestamp() + ".png");
		} catch (Exception e) {
			System.err.println("[CaptureManager] captureWithHighlight failed: " + e.getMessage());
			return null;
		}
	}

	// ═══════════════════════════════════════════════════════════════════════
	// 4. Capture with crosshair on point-of-action
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Captures {@code region} and draws a crosshair on screen-coordinates
	 * {@code (x, y)} — typically the exact click target. X marks the spot;
	 * pirates have always known.
	 *
	 * <p>Useful in the artifact attached to a "click did nothing" ticket:
	 * the reviewer sees instantly that the click landed 4 pixels north of
	 * the actual button.
	 *
	 * @param region   region to capture, in screen coordinates.
	 * @param x        absolute screen X of the crosshair center.
	 * @param y        absolute screen Y of the crosshair center.
	 * @param savePath destination directory for the {@code crosshair_*.png} file.
	 * @return absolute path of the saved file, or null on failure.
	 */
	public String captureWithCrosshair(Region region, int x, int y, String savePath) {
		try {
			BufferedImage img = grab(region);
			Graphics2D g = img.createGraphics();
			g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
			int cx = x - region.x;
			int cy = y - region.y;
			g.setColor(Color.RED);
			g.setStroke(new BasicStroke(2f));
			g.drawLine(cx - 20, cy, cx + 20, cy);
			g.drawLine(cx, cy - 20, cx, cy + 20);
			g.drawOval(cx - 8, cy - 8, 16, 16);
			g.dispose();
			return savePng(img, savePath, "crosshair_" + timestamp() + ".png");
		} catch (Exception e) {
			System.err.println("[CaptureManager] captureWithCrosshair failed: " + e.getMessage());
			return null;
		}
	}

	// ═══════════════════════════════════════════════════════════════════════
	// 5. Capture with text annotation overlay
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Captures {@code region} and overlays {@code label} at the top — bakes
	 * the context directly into the image, vintage Polaroid with marker
	 * on the bottom style.
	 *
	 * <p>Useful for {@code "Step 3: login submit"} or {@code "After dialog
	 * close"} — when the screenshot needs to remember itself why it was taken.
	 *
	 * @param region   region to capture, in screen coordinates.
	 * @param label    text rendered as a white-on-black banner at the top-left.
	 * @param savePath destination directory for the {@code annotated_*.png} file.
	 * @return absolute path of the saved file, or null on failure.
	 */
	public String captureWithAnnotation(Region region, String label, String savePath) {
		try {
			BufferedImage img = grab(region);
			Graphics2D g = img.createGraphics();
			g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
			g.setFont(new Font("Dialog", Font.BOLD, 18));
			int textWidth = g.getFontMetrics().stringWidth(label);
			g.setColor(new Color(0, 0, 0, 180));
			g.fillRect(5, 5, textWidth + 20, 32);
			g.setColor(Color.WHITE);
			g.drawString(label, 15, 28);
			g.dispose();
			return savePng(img, savePath, "annotated_" + timestamp() + ".png");
		} catch (Exception e) {
			System.err.println("[CaptureManager] captureWithAnnotation failed: " + e.getMessage());
			return null;
		}
	}

	// ═══════════════════════════════════════════════════════════════════════
	// 6. Capture only once the region has visually settled
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Polls {@code region} every 100ms, compares consecutive frames byte by
	 * byte. Once the region has been stable for {@code stableMs} milliseconds
	 * (no byte change between two consecutive frames), captures and returns
	 * the path. Times out after {@code maxMs}. Patience, grasshopper — the
	 * screen will settle when it is ready.
	 *
	 * <p>Avoids the classic mistake of capturing mid-animation and getting
	 * a PNG that shows half a sidebar and three quarters of a modal.
	 *
	 * @param region   region to watch and ultimately capture.
	 * @param stableMs milliseconds of byte-identical frames required to declare stability.
	 * @param maxMs    overall timeout; a final capture is still returned on expiry.
	 * @param savePath destination directory for the {@code capture_*.png} file.
	 * @return absolute path of the saved file, or null on failure.
	 */
	public String captureUntilStable(Region region, int stableMs, int maxMs, String savePath) {
		long deadline = System.currentTimeMillis() + maxMs;
		byte[] prev = pngBytes(grab(region));
		long stableSince = -1L;
		while (System.currentTimeMillis() < deadline) {
			sleep(100);
			byte[] curr = pngBytes(grab(region));
			if (java.util.Arrays.equals(prev, curr)) {
				if (stableSince < 0) stableSince = System.currentTimeMillis();
				if (System.currentTimeMillis() - stableSince >= stableMs) {
					return captureRegion(region, savePath);
				}
			} else {
				stableSince = -1L;
				prev = curr;
			}
		}
		System.err.println("[CaptureManager] captureUntilStable timed out after " + maxMs + "ms");
		return captureRegion(region, savePath);
	}

	// ═══════════════════════════════════════════════════════════════════════
	// 7. Direct base64 capture for HTML reports
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Captures {@code region} and returns a PNG-base64 string ready to drop
	 * into HTML as {@code <img src="data:image/png;base64,...">}. The format
	 * spreadsheet warriors and email-report generators love — no file
	 * indirection, no broken hyperlinks three months later.
	 *
	 * <p>Returns null on failure rather than throwing — a logger writing into
	 * a report should not crash the report itself.
	 *
	 * @param region region to capture; null falls back to the thread-local active region.
	 * @return PNG bytes encoded as a base64 string, or null on failure.
	 */
	public String captureToBase64(Region region) {
		try {
			BufferedImage img = grab(region);
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			ImageIO.write(img, "png", out);
			return Base64.getEncoder().encodeToString(out.toByteArray());
		} catch (Exception e) {
			System.err.println("[CaptureManager] captureToBase64 failed: " + e.getMessage());
			return null;
		}
	}

	// ═══════════════════════════════════════════════════════════════════════
	// 8. Auto-capture on error with sidecar stacktrace
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Captures the active region into {@code savePath/error_<timestamp>.png}
	 * and writes a sibling {@code error_<timestamp>.txt} with the throwable's
	 * class, message, and full stacktrace. The post-mortem your future self
	 * will thank you for, when CI fails at 3 AM and the screen is long gone.
	 *
	 * <p>One artifact pair per failure — pair them in the report and you
	 * see both the visual state and the call chain in one click.
	 *
	 * @param t        throwable whose class, message, and stacktrace are dumped to the sidecar text file.
	 * @param savePath destination directory for the {@code error_*.png} and {@code error_*.txt} pair.
	 * @return absolute path of the saved PNG, or null on failure.
	 */
	public String captureOnError(Throwable t, String savePath) {
		Region active = screenHolder.get();
		String ts = timestamp();
		String pngName = "error_" + ts + ".png";
		String txtName = "error_" + ts + ".txt";
		try {
			ensureDir(savePath);
			active.getScreen().capture(active).save(savePath, pngName);
			StringBuilder sb = new StringBuilder();
			sb.append(t.getClass().getName()).append(": ").append(t.getMessage()).append('\n');
			for (StackTraceElement el : t.getStackTrace()) {
				sb.append("\tat ").append(el).append('\n');
			}
			Files.write(Paths.get(savePath, txtName), sb.toString().getBytes());
			return new File(savePath, pngName).getAbsolutePath();
		} catch (Exception e) {
			System.err.println("[CaptureManager] captureOnError failed: " + e.getMessage());
			return null;
		}
	}

	// ═══════════════════════════════════════════════════════════════════════
	// 9. TestRecorder — animated GIF with Thames Mode playback
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Starts a {@link TestRecorder} on {@code region} writing to {@code path}
	 * with default 200 ms polling and {@link TestRecorder#THAMES_MODE} playback.
	 * See {@link TestRecorder} for the lifecycle.
	 *
	 * @param region region to record.
	 * @param path   absolute path of the GIF file to write.
	 * @return the started {@link TestRecorder}; call {@code stop()} to finalise the file.
	 */
	public TestRecorder startRecording(Region region, String path) {
		return startRecording(region, path, 200, TestRecorder.THAMES_MODE);
	}

	/**
	 * Starts a streaming {@link TestRecorder} on {@code region} writing to
	 * {@code path} at the chosen polling interval and playback speedup.
	 *
	 * <p>Frames are encoded and flushed to disk immediately — RAM stays flat
	 * regardless of recording duration. You can record an entire integration
	 * suite without buffering a single megabyte beyond one frame at a time.
	 *
	 * <p>Lower interval = more frames = heavier GIF. Higher interval = lighter
	 * GIF but you may miss the actual interesting transition. Default 200 ms
	 * captures mouse-speed transitions cleanly.
	 *
	 * <p>Defaults to a daemon thread, so a forgotten {@code stop()} will not
	 * keep the JVM alive — the file just ends abruptly when the process dies.
	 * See {@link TestRecorder} for the proper teardown pattern.
	 *
	 * @param region         region to record.
	 * @param path           absolute path of the GIF file to write.
	 * @param pollIntervalMs delay between two consecutive grabs, in milliseconds.
	 * @param speedup        playback acceleration factor; see {@link TestRecorder#THAMES_MODE}.
	 * @return the started {@link TestRecorder}; call {@code stop()} to finalise the file.
	 */
	public TestRecorder startRecording(Region region, String path, int pollIntervalMs, double speedup) {
		TestRecorder rec = new TestRecorder(region, pollIntervalMs, speedup, path);
		rec.start();
		return rec;
	}

	// ═══════════════════════════════════════════════════════════════════════
	// 10. Auto-closing informational popup
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Shows a centered, always-on-top popup with {@code message} that closes
	 * itself after {@code durationMillis}. Unlike that Windows update
	 * notification, this one actually closes when it says it will.
	 *
	 * <p>Non-blocking — returns immediately. Safe to call from any thread.
	 *
	 * @param message        text rendered inside the popup label.
	 * @param durationMillis lifetime of the popup, in milliseconds, before it auto-disposes.
	 */
	public void showAutoClosingPopup(String message, int durationMillis) {
		SwingUtilities.invokeLater(() -> {
			JFrame frame = makeBasePopupFrame();
			JLabel label = makeBaseLabel(message);
			frame.add(label);
			frame.pack();
			frame.setLocationRelativeTo(null);
			frame.setVisible(true);
			Timer t = new Timer(durationMillis, e -> frame.dispose());
			t.setRepeats(false);
			t.start();
		});
	}

	// ═══════════════════════════════════════════════════════════════════════
	// 11. Countdown popup — visible "you have N seconds to act"
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Shows a popup with {@code message} and a live countdown from
	 * {@code seconds} down to zero, then auto-closes. The only timer that
	 * ever shipped on time — partly because it has no dependencies, partly
	 * because Swing's {@code Timer} is older than most of your tests.
	 *
	 * <p>Useful before destructive operations or during human-in-the-loop
	 * debug sessions to give the operator a visible window to intervene.
	 *
	 * @param message prefix rendered before the live remaining-seconds counter.
	 * @param seconds initial countdown value, in whole seconds.
	 */
	public void showCountdownPopup(String message, int seconds) {
		SwingUtilities.invokeLater(() -> {
			JFrame frame = makeBasePopupFrame();
			JLabel label = makeBaseLabel(message + "  " + seconds + "s");
			frame.add(label);
			frame.pack();
			frame.setLocationRelativeTo(null);
			frame.setVisible(true);
			final int[] remaining = { seconds };
			Timer t = new Timer(1000, e -> {
				remaining[0]--;
				if (remaining[0] <= 0) {
					((Timer) e.getSource()).stop();
					frame.dispose();
				} else {
					label.setText(message + "  " + remaining[0] + "s");
					frame.pack();
					frame.setLocationRelativeTo(null);
				}
			});
			t.start();
		});
	}

	// ═══════════════════════════════════════════════════════════════════════
	// Internals — private helpers shared by the methods above
	// ═══════════════════════════════════════════════════════════════════════

	private BufferedImage grab(Region region) {
		Region r = region != null ? region : screenHolder.get();
		ScreenImage si = r.getScreen().capture(r);
		return si.getImage();
	}

	private byte[] pngBytes(BufferedImage img) {
		try {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			ImageIO.write(img, "png", out);
			return out.toByteArray();
		} catch (IOException e) {
			return new byte[0];
		}
	}

	private String savePng(BufferedImage img, String savePath, String name) throws IOException {
		ensureDir(savePath);
		File out = new File(savePath, name);
		ImageIO.write(img, "png", out);
		return out.getAbsolutePath();
	}

	private void ensureDir(String dir) throws IOException {
		Path p = Paths.get(dir);
		if (!Files.isDirectory(p)) Files.createDirectories(p);
	}

	private String timestamp() {
		return LocalDateTime.now().format(TS);
	}

	private void sleep(long ms) {
		try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
	}

	/** Returns a region encompassing every connected monitor. */
	private Region unionAllScreens() {
		int n = Screen.getNumberScreens();
		if (n <= 1) return screenHolder.get();
		int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
		for (int i = 0; i < n; i++) {
			Screen s = new Screen(i);
			minX = Math.min(minX, s.x);
			minY = Math.min(minY, s.y);
			maxX = Math.max(maxX, s.x + s.w);
			maxY = Math.max(maxY, s.y + s.h);
		}
		return Region.create(minX, minY, maxX - minX, maxY - minY);
	}

	private JFrame makeBasePopupFrame() {
		JFrame frame = new JFrame();
		frame.setUndecorated(true);
		frame.setAlwaysOnTop(true);
		frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
		return frame;
	}

	private JLabel makeBaseLabel(String text) {
		JLabel label = new JLabel(text, SwingConstants.CENTER);
		label.setFont(new Font("Dialog", Font.BOLD, 18));
		label.setOpaque(true);
		label.setBackground(new Color(0, 0, 0, 200));
		label.setForeground(Color.WHITE);
		label.setBorder(BorderFactory.createEmptyBorder(20, 30, 20, 30));
		return label;
	}

	// ═══════════════════════════════════════════════════════════════════════
	// TestRecorder — animated screen recorder with Thames Mode playback
	// ═══════════════════════════════════════════════════════════════════════

	/**
	 * Streams region captures directly into an animated GIF on a daemon thread.
	 * Each frame is encoded and flushed the instant it is grabbed — RAM stays
	 * flat regardless of how long the recording lasts.
	 *
	 * <h2>Lifecycle</h2>
	 * <pre>
	 * TestRecorder rec = captureManager.startRecording(loginPanel, "/reports/login_flow.gif");
	 * // ... whole test scenario, duration unknown ...
	 * String gif = rec.stop();  // closes the GIF and returns its path
	 * </pre>
	 *
	 * <p>Place {@code startRecording} in a {@code @BeforeMethod} listener and
	 * {@code stop()} in {@code @AfterMethod}. If you forget to stop, the GIF
	 * stream is never finalised — the file truncates to whatever was flushed
	 * when the JVM died. Tant pis pour vous, but your colleagues will thank
	 * you for the discipline.
	 *
	 * <h2>Thames Mode</h2>
	 * <p>By default the frame delay is divided by {@link #THAMES_MODE} (4×) —
	 * a 60-second test plays back in 15. Tune via
	 * {@link CaptureManager#startRecording(Region, String, int, double)}.
	 *
	 * <h2>Limitations</h2>
	 * <p>Mouse cursor is <em>not</em> rendered in the GIF: the Java AWT
	 * capture pipeline reads the framebuffer directly, and the cursor is an
	 * OS-level overlay drawn by the compositor. This is by design, not a bug
	 * — if you need the cursor, draw it yourself from {@code MouseInfo}.
	 */
	public class TestRecorder {

		/**
		 * Default playback acceleration: 4.0.
		 *
		 * <p>A 60-second test plays back in 15 seconds, sufficient for triage,
		 * deliberately too fast for nostalgia. The visual rendering follows
		 * the proud cadence of late-1970s British comedy chase scenes — rest
		 * assured.
		 *
		 * <p>Set to 1.0 via {@link CaptureManager#startRecording(Region, String,
		 * int, double)} if you enjoy watching your own test slowly. Set to 10.0
		 * for the full Yakety experience (Yakety Axe, Chet Atkins, 1965, since
		 * you ask).
		 */
		public static final double THAMES_MODE = 4.0;

		private final Region region;
		private final int pollIntervalMs;
		private final double speedup;
		private final File outFile;
		private volatile boolean running = false;
		private Thread thread;
		private ImageOutputStream ios;
		private ImageWriter writer;
		private ImageWriteParam param;
		private IIOMetadata sharedMeta;
		private int frameCount = 0;
		private volatile String savedPath;

		TestRecorder(Region region, int pollIntervalMs, double speedup, String path) {
			this.region = region;
			this.pollIntervalMs = pollIntervalMs;
			this.speedup = speedup;
			this.outFile = new File(path);
		}

		/**
		 * Opens the GIF stream and starts the capture daemon. Each frame is
		 * encoded and flushed immediately — RAM stays flat, you can record for
		 * hours without buffering a single full sequence.
		 */
		void start() {
			if (running) return;
			try {
				if (outFile.getParentFile() != null) outFile.getParentFile().mkdirs();
				// Windows Photos and several browser GIF renderers silently clamp any
				// delay below 6 centiseconds to 0 — making the whole sequence flash
				// past in well under a second. We hold the floor at 60 ms (6 cs) so
				// the Thames Mode chase still looks like a chase, not a frame burst.
				int delayMs = (int) Math.max(60, pollIntervalMs / Math.max(0.1, speedup));
				writer = ImageIO.getImageWritersByFormatName("gif").next();
				param = writer.getDefaultWriteParam();
				ImageTypeSpecifier typeSpec =
						ImageTypeSpecifier.createFromBufferedImageType(BufferedImage.TYPE_INT_RGB);
				sharedMeta = writer.getDefaultImageMetadata(typeSpec, param);
				String metaFormat = sharedMeta.getNativeMetadataFormatName();
				IIOMetadataNode root = (IIOMetadataNode) sharedMeta.getAsTree(metaFormat);
				IIOMetadataNode gce = childNode(root, "GraphicControlExtension");
				gce.setAttribute("disposalMethod", "none");
				gce.setAttribute("userInputFlag", "FALSE");
				gce.setAttribute("transparentColorFlag", "FALSE");
				gce.setAttribute("delayTime", String.valueOf(Math.max(1, delayMs / 10)));
				gce.setAttribute("transparentColorIndex", "0");
				IIOMetadataNode appExtensions = childNode(root, "ApplicationExtensions");
				IIOMetadataNode appExt = new IIOMetadataNode("ApplicationExtension");
				appExt.setAttribute("applicationID", "NETSCAPE");
				appExt.setAttribute("authenticationCode", "2.0");
				appExt.setUserObject(new byte[] { 0x01, 0x00, 0x00 });
				appExtensions.appendChild(appExt);
				sharedMeta.setFromTree(metaFormat, root);
				ios = ImageIO.createImageOutputStream(outFile);
				writer.setOutput(ios);
				writer.prepareWriteSequence(null);
			} catch (IOException e) {
				System.err.println("[TestRecorder] start failed: " + e.getMessage());
				return;
			}
			running = true;
			thread = new Thread(() -> {
				while (running) {
					try {
						BufferedImage frame = grab(region);
						BufferedImage rgb = toIntRgb(frame);
						synchronized (TestRecorder.this) {
							writer.writeToSequence(new IIOImage(rgb, null, sharedMeta), param);
							frameCount++;
						}
						// frame and rgb fall out of scope here — GC reclaims them
					} catch (Exception e) {
						System.err.println("[TestRecorder] frame write failed: " + e.getMessage());
					}
					try { Thread.sleep(pollIntervalMs); }
					catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
				}
			}, "TestRecorder-" + System.identityHashCode(this));
			thread.setDaemon(true);
			thread.start();
		}

		/**
		 * Stops the recording thread, closes the GIF stream cleanly, and returns
		 * the file path. Subsequent calls are no-ops.
		 *
		 * @return absolute path of the finalised GIF file, or null on failure.
		 */
		public String stop() {
			if (!running && savedPath != null) return savedPath;
			running = false;
			if (thread != null) {
				try { thread.join(2000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
			}
			try {
				synchronized (this) {
					if (writer != null) {
						writer.endWriteSequence();
						writer.dispose();
						writer = null;
					}
					if (ios != null) {
						ios.close();
						ios = null;
					}
				}
				savedPath = outFile.getAbsolutePath();
				return savedPath;
			} catch (IOException e) {
				System.err.println("[TestRecorder] stop failed: " + e.getMessage());
				return null;
			}
		}

		/** Returns the number of frames recorded so far — handy for assertions. */
		public synchronized int frameCount() {
			return frameCount;
		}

		/** Returns the destination path passed at start. */
		public String path() {
			return outFile.getAbsolutePath();
		}
	}

	// ═══════════════════════════════════════════════════════════════════════
	// Shared helpers for animated-GIF metadata encoding
	// ═══════════════════════════════════════════════════════════════════════

	private static IIOMetadataNode childNode(IIOMetadataNode root, String name) {
		for (int i = 0; i < root.getLength(); i++) {
			if (root.item(i).getNodeName().equalsIgnoreCase(name)) {
				return (IIOMetadataNode) root.item(i);
			}
		}
		IIOMetadataNode node = new IIOMetadataNode(name);
		root.appendChild(node);
		return node;
	}

	private static BufferedImage toIntRgb(BufferedImage src) {
		if (src.getType() == BufferedImage.TYPE_INT_RGB) return src;
		BufferedImage rgb = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
		Graphics2D g = rgb.createGraphics();
		g.drawImage(src, 0, 0, Color.BLACK, null);
		g.dispose();
		return rgb;
	}
}
