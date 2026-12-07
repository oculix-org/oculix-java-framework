package com.oculix.framework.config;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.sikuli.basics.Settings;
import org.sikuli.script.FindFailed;
import org.sikuli.script.Match;
import org.sikuli.script.Region;
import org.sikuli.script.Screen;
import org.sikuli.script.ScreenImage;
import org.sikuli.vnc.VNCScreen;

import com.sikulix.vnc.VNCClient;



/**
 * <h1>ScreenOperationsConfig &mdash; the bedrock that starts before everything else.</h1>
 *
 * <p>This class initialises SikuliX, applies performance settings, detects the
 * project directory, and steps out of the way. It works in standalone mode and,
 * with a little configuration, in just about any test runner you can point at
 * it. It does not make coffee. That is the one complaint that can fairly be
 * levelled at it.</p>
 *
 * <p>The inner {@link RunConfiguration} class deserves a note. It is a
 * self-contained, immutable, singleton, builder-based configuration resolver
 * that auto-detects the project root by walking up the file tree looking for a
 * {@code .prj} marker file. Resolution order is: system property &gt;
 * environment variable &gt; auto-detection &gt; default. Over-engineered?
 * Possibly. Works everywhere without changing anything? Absolutely.</p>
 *
 * <p>When SikuliX operates on a {@link VNCScreen}, it has a tendency to lose
 * the reference to the remote screen at the least opportune moment &mdash;
 * typically during a {@code find()} or a {@code click()} on a target that does
 * not respond quickly enough. The chosen mitigation is to proxy all critical
 * operations to the original {@code VNCScreen} with a small pause before each
 * interaction, to let the RFB protocol catch its breath. The delay is hard-coded
 * because experience suggested no value of "configurable" survived contact with
 * production traffic.</p>
 *
 * <p>Each SikuliX setting applied at startup was learned the hard way:</p>
 * <ul>
 *   <li>{@code MoveMouseDelay = 0} &mdash; cursors do not need to drift across
 *       the screen at YouTube-tutorial pace.</li>
 *   <li>{@code WaitScanRate = 15} &mdash; three scans per second is fine for
 *       a developer on Monday morning, not for a CI test framework.</li>
 *   <li>{@code ActionLogs = false} and {@code InfoLogs = false} &mdash; SikuliX,
 *       left to its own devices, produces industrial-grade log volumes on topics
 *       no one asked about.</li>
 *   <li>{@code CheckLastSeen = false} &mdash; fresh captures, not memories.</li>
 * </ul>
 *
 * <p>In short: this class configures what must be configured, detects what can
 * be detected, and steps aside to let the real work happen. Exactly like a good
 * architect. Or a good coffee.</p>
 *
 * @author Julien Mer
 * @version 1.0
 * @since 2025
 * @see ScreenOperationsManager
 */

public abstract class ScreenOperationsConfig {

	/**
	 * Per-thread active {@link Region} used by every Manager as its
	 * targeting context.
	 *
	 * <p>This is the core of the framework's parallel-session model.
	 * When two threads drive two different screens (for example, two
	 * VNC viewers, or a primary screen plus a secondary monitor) each
	 * thread sets its own {@code Region} here, and Manager calls
	 * dispatch to that region instead of OculiX's process-global
	 * primary screen.</p>
	 *
	 * <p>Resolution order when a Manager needs a target:
	 * {@code screenHolder.get()} &rarr; {@link #base} &rarr; OculiX
	 * primary screen. A test that does not care about parallel sessions
	 * never has to touch this field.</p>
	 *
	 * <p>Per-thread holder for the active search region.</p>
	 *
	 * <p>Declared as {@link InheritableThreadLocal} so that child threads
	 * created by a parent thread (e.g. via an {@link java.util.concurrent.ExecutorService}
	 * or a {@link java.util.stream.Stream#parallel()}) inherit the parent's
	 * region at thread creation time. Subsequent reassignments in the parent
	 * are NOT propagated to already-created children — this is the standard
	 * {@code InheritableThreadLocal} contract.</p>
	 */
	protected static InheritableThreadLocal<Region> screenHolder = new InheritableThreadLocal<>();

	/**
	 * Per-instance fallback {@link Region}, used when
	 * {@link #screenHolder} is unset for the current thread.
	 */
	protected Region base = null;

	/**
	 * Duration, in seconds, that successful matches are highlighted on screen.
	 *
	 * <p>Zero disables the highlight overlay entirely. Bump it during local
	 * debugging if you want to see what the Managers are matching.</p>
	 */
	public static final int highlightDelay = 0;

	/**
	 * Default similarity threshold applied to image matches when no
	 * per-call value is supplied.
	 *
	 * <p>Set high on purpose: the framework prefers a hard miss over a
	 * fuzzy hit, because a wrong click is more expensive than a missed
	 * one.</p>
	 */
	protected static final double SIMILARITY_THRESHOLD = 0.99;




	/**
	 * <h3>📁 RunConfiguration - Project Path &amp; Execution Configuration</h3>
	 * <p>
	 * Inner static class providing comprehensive execution configuration with auto-detection.
	 * </p>
	 *
	 * <h4>Internal composition</h4>
	 * <p>
	 * As of version 2.1, {@code RunConfiguration} is an aggregate of five
	 * immutable sub-configs, each owning a coherent slice of the surface:
	 * </p>
	 * <ul>
	 *   <li>{@link PathConfig} — project root, logs, reports.</li>
	 *   <li>{@link TimeoutConfig} — global and per-platform timeouts.</li>
	 *   <li>{@link MobileConfig} — Appium directory, log file, device platform.</li>
	 *   <li>{@link NetworkConfig} — session server, proxy toggles, existing session attach.</li>
	 *   <li>{@link ExecutionConfig} — host, execution source, feature flags, debug modes.</li>
	 * </ul>
	 * <p>
	 * The legacy static getters ({@code getProjectDir()}, {@code getTimeOut()},
	 * etc.) are preserved unchanged and now delegate to the matching sub-config,
	 * so existing call sites keep compiling and running with no edit.
	 * </p>
	 *
	 * <h4>Features</h4>
	 * <ul>
	 *   <li><b>Auto-detection</b> - Finds project root via {@code .prj} file traversal</li>
	 *   <li><b>Multi-source resolution</b> - System Property → Environment Variable → Default</li>
	 *   <li><b>Immutable</b> - Thread-safe by design, no synchronization needed</li>
	 *   <li><b>Builder pattern</b> - For custom/test configurations</li>
	 * </ul>
	 *
	 * <h4>Resolution Priority</h4>
	 * <table border="1">
	 *   <tr><th>Priority</th><th>Source</th><th>Example</th></tr>
	 *   <tr><td>1</td><td>System Property</td><td>{@code -Dproject.dir=/path}</td></tr>
	 *   <tr><td>2</td><td>Environment Variable</td><td>{@code PROJECT_DIR=/path}</td></tr>
	 *   <tr><td>3</td><td>Auto-detection</td><td>Traverse up to find {@code .prj}</td></tr>
	 *   <tr><td>4</td><td>Default</td><td>{@code user.dir}</td></tr>
	 * </table>
	 *
	 * <h4>Usage</h4>
	 * <pre>{@code
	 * // Simple static access (unchanged API)
	 * String projectRoot = RunConfiguration.getProjectDir();
	 * String reportsPath = RunConfiguration.getReportFolder();
	 * int timeout = RunConfiguration.getTimeOut();
	 *
	 * // Modern access via the typed sub-configs
	 * String projectRoot2 = RunConfiguration.get().path().projectDir();
	 * int timeout2        = RunConfiguration.get().timeouts().timeout();
	 *
	 * // Check features
	 * if (RunConfiguration.shouldApplySelfHealing()) {
	 *     // Self-healing logic
	 * }
	 *
	 * // Custom configuration for tests
	 * RunConfiguration testConfig = new RunConfiguration.Builder()
	 *     .projectDir("/tmp/test-project")
	 *     .timeout(5)
	 *     .selfHealingEnabled(false)
	 *     .build();
	 * }</pre>
	 *
	 * @author Julien Mer
	 * @version 2.1
	 * @since 2025
	 */
	protected static final class RunConfiguration {

		private static final RunConfiguration INSTANCE = detect();

		// ═══════════════════════════════════════════════════════════════════════
		// FIVE COMPOSED SUB-CONFIGS
		// ═══════════════════════════════════════════════════════════════════════

		/** Path-related fields (project root, logs, reports). */
		private final PathConfig path;
		/** Timeout-related fields (global and per-platform). */
		private final TimeoutConfig timeouts;
		/** Mobile / Appium-related fields. */
		private final MobileConfig mobile;
		/** Network-related fields (session server, proxy, existing session attach). */
		private final NetworkConfig network;
		/** Execution metadata, host info, feature flags and debug modes. */
		private final ExecutionConfig execution;

		// ═══════════════════════════════════════════════════════════════════════
		// PRIVATE CONSTRUCTOR
		// ═══════════════════════════════════════════════════════════════════════

		/**
		 * Assembles a {@link RunConfiguration} from a {@link Builder} by
		 * grouping its raw fields into the five immutable sub-configs.
		 *
		 * <p>Only the {@link Builder} is allowed to call this constructor;
		 * the surface remains the same as before (single private
		 * {@code RunConfiguration(Builder)} constructor) so call sites do
		 * not see the composition shift.</p>
		 *
		 * @param builder the fully-configured builder
		 */
		private RunConfiguration(Builder builder) {
			this.path = new PathConfig(
					builder.projectDir,
					builder.projectName,
					builder.logFolderPath,
					builder.logbackConfigFileLocation,
					builder.reportFolder);

			this.timeouts = new TimeoutConfig(
					builder.timeout,
					builder.elementTimeoutWeb,
					builder.elementTimeoutMobile,
					builder.elementTimeoutWindows,
					builder.appiumNewCommandTimeout);

			this.mobile = new MobileConfig(
					builder.appiumLogFilePath,
					builder.appiumDirectory,
					builder.deviceConsoleExecutable,
					builder.devicePlatform,
					builder.mobileImageBasedTestingEnabled);

			this.network = new NetworkConfig(
					builder.sessionServerHost,
					builder.sessionServerPort,
					builder.customizeRequestTimeout,
					builder.customizeRequestResponseSizeLimit,
					builder.harFileGeneration,
					builder.existingSessionSessionId,
					builder.existingSessionServerUrl,
					builder.existingSessionDriverType,
					builder.existingSessionWebSocketUrl,
					builder.existingBrowserType);

			this.execution = new ExecutionConfig(
					builder.userFullName,
					builder.hostName,
					builder.hostOS,
					builder.hostAddress,
					builder.hostPort,
					builder.appVersion,
					builder.executionSource,
					builder.executionSourceName,
					builder.executionSourceId,
					builder.executionSourceDescription,
					builder.executedEntity,
					builder.executionProfile,
					builder.runningMode,
					builder.defaultFailureHandling,
					builder.failedTestThreshold,
					Collections.unmodifiableMap(new HashMap<>(builder.overridingParameters)),
					Collections.unmodifiableList(new ArrayList<>(builder.pluginTestListeners)),
					builder.selfHealingEnabled,
					builder.selfHealingMobileEnabled,
					builder.timeCapsuleEnabled,
					builder.flutterAppTestingEnabled,
					builder.canvasTextExtractionEnabled,
					builder.closedShadowDOMEnabled,
					builder.terminateDriverAfterTestCase,
					builder.terminateDriverAfterTestSuite,
					builder.runningDebugMode,
					builder.launchingDebugMode,
					builder.hideHostname,
					builder.playback,
					builder.enhancedWaitingEnabled,
					Collections.unmodifiableList(new ArrayList<>(builder.excludedWebUIKeywordsFromSelfHealing)),
					Collections.unmodifiableList(new ArrayList<>(builder.excludedMobileKeywordsFromSelfHealing)),
					builder.capturedObjectsCacheFile,
					Collections.unmodifiableMap(new HashMap<>(builder.collectedTestDataProperties)));
		}

		// ═══════════════════════════════════════════════════════════════════════
		// SUB-CONFIG ACCESSORS (modern, typed surface)
		// ═══════════════════════════════════════════════════════════════════════

		/**
		 * Returns the {@link PathConfig} sub-config (project root, logs, reports).
		 *
		 * @return the path sub-config, never {@code null}
		 */
		public PathConfig path()           { return path; }

		/**
		 * Returns the {@link TimeoutConfig} sub-config (global and per-platform timeouts).
		 *
		 * @return the timeout sub-config, never {@code null}
		 */
		public TimeoutConfig timeouts()    { return timeouts; }

		/**
		 * Returns the {@link MobileConfig} sub-config (Appium and device).
		 *
		 * @return the mobile sub-config, never {@code null}
		 */
		public MobileConfig mobile()       { return mobile; }

		/**
		 * Returns the {@link NetworkConfig} sub-config (session server, proxy, existing session).
		 *
		 * @return the network sub-config, never {@code null}
		 */
		public NetworkConfig network()     { return network; }

		/**
		 * Returns the {@link ExecutionConfig} sub-config (host, execution metadata, feature flags).
		 *
		 * @return the execution sub-config, never {@code null}
		 */
		public ExecutionConfig execution() { return execution; }

		// ═══════════════════════════════════════════════════════════════════════
		// AUTO-DETECTION
		// ═══════════════════════════════════════════════════════════════════════
		private static RunConfiguration detect() {
			String projectDir = detectProjectDir();
			String hostOS = System.getProperty("os.name", "Unknown");
			String hostName = resolveHostName();

			return new Builder()
					// Projet / Environnement
					.projectDir(projectDir)
					.projectName(resolve("PROJECT_NAME", new File(projectDir).getName()))
					.userFullName(resolve("USER_FULL_NAME", System.getProperty("user.name", "Unknown")))
					.hostName(hostName)
					.hostOS(hostOS)
					.hostAddress(resolve("HOST_ADDRESS", "127.0.0.1"))
					.hostPort(resolveInt("HOST_PORT", 0))
					.appVersion(resolve("APP_VERSION", "1.0.0"))

					// Execution
					.executionSource(resolve("EXECUTION_SOURCE", ""))
					.executionSourceName(resolve("EXECUTION_SOURCE_NAME", ""))
					.executionSourceId(resolve("EXECUTION_SOURCE_ID", ""))
					.executionSourceDescription(resolve("EXECUTION_SOURCE_DESCRIPTION", ""))
					.executedEntity(resolve("EXECUTED_ENTITY", ""))
					.executionProfile(resolve("EXECUTION_PROFILE", "default"))
					.runningMode(resolve("RUNNING_MODE", "NONE"))
					.defaultFailureHandling(resolve("DEFAULT_FAILURE_HANDLING", "STOP_ON_FAILURE"))
					.failedTestThreshold(resolveInt("FAILED_TEST_THRESHOLD", -1))

					// Timeouts
					.timeout(resolveInt("TIMEOUT", 30))
					.elementTimeoutWeb(resolveInt("ELEMENT_TIMEOUT_WEB", 30))
					.elementTimeoutMobile(resolveInt("ELEMENT_TIMEOUT_MOBILE", 30))
					.elementTimeoutWindows(resolveInt("ELEMENT_TIMEOUT_WINDOWS", 30))
					.appiumNewCommandTimeout(resolveIntOrNull("APPIUM_NEW_COMMAND_TIMEOUT"))

					// Logs / Reports
					.logFolderPath(resolve("LOG_FOLDER", projectDir + File.separator + "Logs"))
					.logbackConfigFileLocation(resolve("LOGBACK_CONFIG", ""))
					.reportFolder(resolve("REPORT_FOLDER", projectDir + File.separator + "Reports"))

					// Mobile / Appium
					.appiumLogFilePath(resolve("APPIUM_LOG_FILE", ""))
					.appiumDirectory(resolve("APPIUM_DIRECTORY", ""))
					.deviceConsoleExecutable(resolve("DEVICE_CONSOLE_EXECUTABLE", ""))
					.devicePlatform(resolve("DEVICE_PLATFORM", ""))
					.mobileImageBasedTestingEnabled(resolveBoolean("MOBILE_IMAGE_BASED_TESTING", false))

					// Proxy / Network
					.sessionServerHost(resolve("SESSION_SERVER_HOST", "localhost"))
					.sessionServerPort(resolveInt("SESSION_SERVER_PORT", 0))
					.customizeRequestTimeout(resolveBoolean("CUSTOMIZE_REQUEST_TIMEOUT", false))
					.customizeRequestResponseSizeLimit(resolveBoolean("CUSTOMIZE_REQUEST_RESPONSE_SIZE_LIMIT", false))
					.harFileGeneration(resolveBoolean("HAR_FILE_GENERATION", true))

					// Existing sessions
					.existingSessionSessionId(resolve("EXISTING_SESSION_ID", ""))
					.existingSessionServerUrl(resolve("EXISTING_SESSION_SERVER_URL", ""))
					.existingSessionDriverType(resolve("EXISTING_SESSION_DRIVER_TYPE", ""))
					.existingSessionWebSocketUrl(resolve("EXISTING_SESSION_WEBSOCKET_URL", ""))
					.existingBrowserType(resolve("EXISTING_BROWSER_TYPE", ""))

					// Feature flags
					.selfHealingEnabled(resolveBoolean("SELF_HEALING_ENABLED", false))
					.selfHealingMobileEnabled(resolveBoolean("SELF_HEALING_MOBILE_ENABLED", false))
					.timeCapsuleEnabled(resolveBoolean("TIME_CAPSULE_ENABLED", false))
					.flutterAppTestingEnabled(resolveBoolean("FLUTTER_APP_TESTING_ENABLED", false))
					.canvasTextExtractionEnabled(resolveBoolean("CANVAS_TEXT_EXTRACTION_ENABLED", false))
					.closedShadowDOMEnabled(resolveBoolean("CLOSED_SHADOW_DOM_ENABLED", false))
					.terminateDriverAfterTestCase(resolveBoolean("TERMINATE_DRIVER_AFTER_TEST_CASE", false))
					.terminateDriverAfterTestSuite(resolveBoolean("TERMINATE_DRIVER_AFTER_TEST_SUITE", false))
					.runningDebugMode(resolveBoolean("RUNNING_DEBUG_MODE", false))
					.launchingDebugMode(resolveBoolean("LAUNCHING_DEBUG_MODE", false))
					.hideHostname(resolveBoolean("HIDE_HOSTNAME", false))
					.playback(resolveBoolean("PLAYBACK", false))
					.enhancedWaitingEnabled(resolveBoolean("ENHANCED_WAITING_ENABLED", true))

					// Misc
					.capturedObjectsCacheFile(resolve("CAPTURED_OBJECTS_CACHE_FILE", ""))

					.build();
		}

		// ═══════════════════════════════════════════════════════════════════════
		// RESOLUTION HELPERS
		// ═══════════════════════════════════════════════════════════════════════

		/**
		 * Walks up the file tree looking for a .prj marker to locate the project root.
		 */
		private static String detectProjectDir() {
			File dir = new File(System.getProperty("user.dir"));
			while (dir != null) {
				File[] prjFiles = dir.listFiles((d, name) -> name.endsWith(".prj"));
				if (prjFiles != null && prjFiles.length > 0) {
					return dir.getAbsolutePath();
				}
				dir = dir.getParentFile();
			}
			return resolve("PROJECT_DIR", System.getProperty("user.dir"));
		}

		/**
		 * Safely resolves the local hostname.
		 */
		private static String resolveHostName() {
			try {
				return java.net.InetAddress.getLocalHost().getHostName();
			} catch (Exception e) {
				return resolve("HOST_NAME", "localhost");
			}
		}

		/**
		 * Multi-source resolution: system property -&gt; environment variable -&gt; default.
		 * Naming convention: ENV_VAR is mapped to env.var as a system property.
		 */
		private static String resolve(String key, String defaultValue) {
			String sysPropKey = key.toLowerCase().replace('_', '.');
			String sysProp = System.getProperty(sysPropKey);
			if (sysProp != null && !sysProp.isEmpty()) {
				return sysProp;
			}
			String envVar = System.getenv(key);
			if (envVar != null && !envVar.isEmpty()) {
				return envVar;
			}
			return defaultValue;
		}

		private static int resolveInt(String key, int defaultValue) {
			String value = resolve(key, "");
			if (value.isEmpty()) {
				return defaultValue;
			}
			try {
				return Integer.parseInt(value);
			} catch (NumberFormatException e) {
				return defaultValue;
			}
		}

		private static Integer resolveIntOrNull(String key) {
			String value = resolve(key, "");
			if (value.isEmpty()) {
				return null;
			}
			try {
				return Integer.parseInt(value);
			} catch (NumberFormatException e) {
				return null;
			}
		}

		private static boolean resolveBoolean(String key, boolean defaultValue) {
			String value = resolve(key, "");
			if (value.isEmpty()) {
				return defaultValue;
			}
			return Boolean.parseBoolean(value) || "1".equals(value) || "yes".equalsIgnoreCase(value);
		}

		// ═══════════════════════════════════════════════════════════════════════
		// INSTANCE ACCESS
		// ═══════════════════════════════════════════════════════════════════════

		/** @return the singleton instance */
		public static RunConfiguration get() { return INSTANCE; }

		// ═══════════════════════════════════════════════════════════════════════
		// STATIC API - PROJECT / ENVIRONMENT
		// (backward-compatible getters — delegate to the matching sub-config)
		// ═══════════════════════════════════════════════════════════════════════

		/** @return absolute path of the project directory */
		public static String getProjectDir() { return INSTANCE.path.projectDir(); }

		/** @return project name */
		public static String getProjectName() { return INSTANCE.path.projectName(); }

		/** @return full user name */
		public static String getUserFullName() { return INSTANCE.execution.userFullName(); }

		/** @return host name */
		public static String getHostName() { return INSTANCE.execution.hostName(); }

		/** @return host OS */
		public static String getOS() { return INSTANCE.execution.hostOS(); }

		/** @return host IP address */
		public static String getHostAddress() { return INSTANCE.execution.hostAddress(); }

		/** @return host port */
		public static int getPort() { return INSTANCE.execution.hostPort(); }

		/** @return app version */
		public static String getAppVersion() { return INSTANCE.execution.appVersion(); }

		// ═══════════════════════════════════════════════════════════════════════
		// STATIC API - EXECUTION
		// ═══════════════════════════════════════════════════════════════════════

		/** @return absolute path of the execution source */
		public static String getExecutionSource() { return INSTANCE.execution.executionSource(); }

		/** @return execution source name */
		public static String getExecutionSourceName() { return INSTANCE.execution.executionSourceName(); }

		/** @return execution source ID */
		public static String getExecutionSourceId() { return INSTANCE.execution.executionSourceId(); }

		/** @return execution source description */
		public static String getExecutionSourceDescription() { return INSTANCE.execution.executionSourceDescription(); }

		/** @return executed entity */
		public static String getExecutedEntity() { return INSTANCE.execution.executedEntity(); }

		/** @return execution profile (default: "default") */
		public static String getExecutionProfile() { return INSTANCE.execution.executionProfile(); }

		/** @return running mode */
		public static String getRunningMode() { return INSTANCE.execution.runningMode(); }

		/** @return default failure handling */
		public static String getDefaultFailureHandling() { return INSTANCE.execution.defaultFailureHandling(); }

		/** @return failed-test threshold (-1 if unset) */
		public static int getFailedTestThreshold() { return INSTANCE.execution.failedTestThreshold(); }

		/** @return overriding parameters (immutable) */
		public static Map<String, Object> getOverridingParameters() { return INSTANCE.execution.overridingParameters(); }

		/**
		 * Returns the value of a single overriding parameter, by name.
		 *
		 * @param name parameter key as stored in the overriding-parameters map
		 * @return the value as a {@code String}, or {@code null} if the key is absent
		 */
		public static String getOverridingProperty(String name) {
			Object value = INSTANCE.execution.overridingParameters().get(name);
			return value != null ? String.valueOf(value) : null;
		}

		/** @return list of plugin test listeners */
		public static List<String> getPluginTestListeners() { return INSTANCE.execution.pluginTestListeners(); }

		// ═══════════════════════════════════════════════════════════════════════
		// STATIC API - TIMEOUTS
		// ═══════════════════════════════════════════════════════════════════════

		/** @return execution timeout in seconds */
		public static int getTimeOut() { return INSTANCE.timeouts.timeout(); }

		/** @return execution timeout in milliseconds */
		public static long getTimeOutInMillis() { return INSTANCE.timeouts.timeout() * 1000L; }

		/** @return Web element timeout in seconds */
		public static int getElementTimeoutForWeb() { return INSTANCE.timeouts.elementTimeoutWeb(); }

		/** @return Web element timeout in milliseconds */
		public static long getElementTimeoutForWebInMillis() { return INSTANCE.timeouts.elementTimeoutWeb() * 1000L; }

		/** @return Mobile element timeout in seconds */
		public static int getElementTimeoutForMobile() { return INSTANCE.timeouts.elementTimeoutMobile(); }

		/** @return Windows element timeout in seconds */
		public static int getElementTimeoutForWindows() { return INSTANCE.timeouts.elementTimeoutWindows(); }

		/** @return Appium new-command timeout (optional) */
		public static Optional<Integer> getAppiumNewCommandTimeout() {
			return Optional.ofNullable(INSTANCE.timeouts.appiumNewCommandTimeout());
		}

		// ═══════════════════════════════════════════════════════════════════════
		// STATIC API - LOGS / REPORTS
		// ═══════════════════════════════════════════════════════════════════════

		/** @return logs folder path */
		public static String getLogFolderPath() { return INSTANCE.path.logFolderPath(); }

		/** @return Logback config file location */
		public static String getLogbackConfigFileLocation() { return INSTANCE.path.logbackConfigFileLocation(); }

		/** @return reports folder path */
		public static String getReportFolder() { return INSTANCE.path.reportFolder(); }

		// ═══════════════════════════════════════════════════════════════════════
		// STATIC API - MOBILE / APPIUM
		// ═══════════════════════════════════════════════════════════════════════

		/** @return Appium log file path */
		public static String getAppiumLogFilePath() { return INSTANCE.mobile.appiumLogFilePath(); }

		/** @return Appium directory */
		public static String getAppiumDirectory() { return INSTANCE.mobile.appiumDirectory(); }

		/** @return device console executable */
		public static String getDeviceConsoleExecutable() { return INSTANCE.mobile.deviceConsoleExecutable(); }

		/** @return device platform (Android/iOS) */
		public static String getDevicePlatform() { return INSTANCE.mobile.devicePlatform(); }

		/** @return true if mobile image-based testing is enabled */
		public static boolean canUseMobileImageBasedTesting() { return INSTANCE.mobile.mobileImageBasedTestingEnabled(); }

		// ═══════════════════════════════════════════════════════════════════════
		// STATIC API - PROXY / NETWORK
		// ═══════════════════════════════════════════════════════════════════════

		/** @return session server host */
		public static String getSessionServerHost() { return INSTANCE.network.sessionServerHost(); }

		/** @return session server port */
		public static int getSessionServerPort() { return INSTANCE.network.sessionServerPort(); }

		/** @return true if request timeout is customisable */
		public static boolean canCustomizeRequestTimeout() { return INSTANCE.network.customizeRequestTimeout(); }

		/** @return true if response size limit is customisable */
		public static boolean canCustomizeRequestResponseSizeLimit() { return INSTANCE.network.customizeRequestResponseSizeLimit(); }

		/** @return true if HAR file generation is enabled */
		public static boolean getHarFileGeneration() { return INSTANCE.network.harFileGeneration(); }

		// ═══════════════════════════════════════════════════════════════════════
		// STATIC API - EXISTING SESSIONS
		// ═══════════════════════════════════════════════════════════════════════

		/** @return existing session ID */
		public static String getExistingSessionSessionId() { return INSTANCE.network.existingSessionSessionId(); }

		/** @return existing session server URL */
		public static String getExistingSessionServerUrl() { return INSTANCE.network.existingSessionServerUrl(); }

		/** @return existing session driver type */
		public static String getExistingSessionDriverType() { return INSTANCE.network.existingSessionDriverType(); }

		/** @return existing session WebSocket URL */
		public static String getExistingSessionWebSocketUrl() { return INSTANCE.network.existingSessionWebSocketUrl(); }

		/** @return existing browser type */
		public static String getExistingBrowserType() { return INSTANCE.network.existingBrowserType(); }

		// ═══════════════════════════════════════════════════════════════════════
		// STATIC API - FEATURE FLAGS
		// ═══════════════════════════════════════════════════════════════════════

		/** @return true if Web self-healing is enabled */
		public static boolean shouldApplySelfHealing() { return INSTANCE.execution.selfHealingEnabled(); }

		/** @return true if Mobile self-healing is enabled */
		public static boolean shouldApplySelfHealingForMobile() { return INSTANCE.execution.selfHealingMobileEnabled(); }

		/** @return true if Time Capsule is enabled */
		public static boolean shouldApplyTimeCapsule() { return INSTANCE.execution.timeCapsuleEnabled(); }

		/** @return true if Flutter app testing is enabled */
		public static boolean isFlutterAppTestingEnabled() { return INSTANCE.execution.flutterAppTestingEnabled(); }

		/** @return true if Canvas text extraction is enabled */
		public static boolean isCanvasTextExtractionEnabled() { return INSTANCE.execution.canvasTextExtractionEnabled(); }

		/** @return true if closed Shadow DOM testing is enabled */
		public static boolean isClosedShadowDOMTestingEnabled() { return INSTANCE.execution.closedShadowDOMEnabled(); }

		/** @return true if the driver must be terminated after each test case */
		public static boolean shouldTerminateDriverAfterTestCase() { return INSTANCE.execution.terminateDriverAfterTestCase(); }

		/** @return true if the driver must be terminated after the test suite */
		public static boolean shouldTerminateDriverAfterTestSuite() { return INSTANCE.execution.terminateDriverAfterTestSuite(); }

		/** @return true if in debug mode */
		public static boolean isRunningDebugMode() { return INSTANCE.execution.runningDebugMode(); }

		/** @return true if in launching debug mode */
		public static boolean isLaunchingDebugMode() { return INSTANCE.execution.launchingDebugMode(); }

		/** @return true if the hostname should be hidden */
		public static boolean isHideHostname() { return INSTANCE.execution.hideHostname(); }

		/** @return true if in playback mode */
		public static boolean isPlayback() { return INSTANCE.execution.playback(); }

		/** @return true if enhanced waiting is enabled */
		public static boolean getEnhancedWaitingEnabled() { return INSTANCE.execution.enhancedWaitingEnabled(); }

		// ═══════════════════════════════════════════════════════════════════════
		// STATIC API - SELF-HEALING CONFIG
		// ═══════════════════════════════════════════════════════════════════════

		/** @return list of WebUI keywords excluded from self-healing */
		public static List<String> getExcludedWebUIKeywordsFromSelfHealing() {
			return INSTANCE.execution.excludedWebUIKeywordsFromSelfHealing();
		}

		/** @return list of Mobile keywords excluded from self-healing */
		public static List<String> getExcludedMobileKeywordsFromSelfHealing() {
			return INSTANCE.execution.excludedMobileKeywordsFromSelfHealing();
		}

		// ═══════════════════════════════════════════════════════════════════════
		// STATIC API - MISC
		// ═══════════════════════════════════════════════════════════════════════

		/** @return captured-objects cache file path */
		public static String getCapturedObjectsCacheFile() { return INSTANCE.execution.capturedObjectsCacheFile(); }

		/** @return collected test data properties */
		public static Map<String, String> getCollectedTestDataProperties() {
			return INSTANCE.execution.collectedTestDataProperties();
		}

		// ═══════════════════════════════════════════════════════════════════════
		// BUILDER
		// ═══════════════════════════════════════════════════════════════════════

		/**
		 * Fluent builder for {@link RunConfiguration} — used for custom
		 * configurations (tests, special cases) when the auto-detected
		 * singleton is not appropriate.
		 *
		 * <p>Every setter returns {@code this} so calls can be chained.
		 * Call {@link #build()} once all desired values have been set;
		 * un-set fields fall back to documented defaults
		 * (empty string, {@code -1}, {@code false}, {@code null} for
		 * {@link Integer} timeouts, etc.).</p>
		 *
		 * <p>Builder instances are not thread-safe; construct, configure,
		 * and {@code build()} on a single thread.</p>
		 *
		 * <p>Internally, {@link #build()} groups the builder's flat field
		 * set into the five immutable sub-configs that compose a
		 * {@link RunConfiguration}. Existing call sites that chain setters
		 * directly on this builder keep working unchanged.</p>
		 */
		public static class Builder {
			// Projet / Environnement
			private String projectDir = "";
			private String projectName = "";
			private String userFullName = "";
			private String hostName = "localhost";
			private String hostOS = "";
			private String hostAddress = "127.0.0.1";
			private int hostPort = 0;
			private String appVersion = "1.0.0";

			// Execution
			private String executionSource = "";
			private String executionSourceName = "";
			private String executionSourceId = "";
			private String executionSourceDescription = "";
			private String executedEntity = "";
			private String executionProfile = "default";
			private String runningMode = "NONE";
			private String defaultFailureHandling = "STOP_ON_FAILURE";
			private int failedTestThreshold = -1;
			private Map<String, Object> overridingParameters = new HashMap<>();
			private List<String> pluginTestListeners = new ArrayList<>();

			// Timeouts
			private int timeout = 30;
			private int elementTimeoutWeb = 30;
			private int elementTimeoutMobile = 30;
			private int elementTimeoutWindows = 30;
			private Integer appiumNewCommandTimeout = null;

			// Logs / Reports
			private String logFolderPath = "";
			private String logbackConfigFileLocation = "";
			private String reportFolder = "";

			// Mobile / Appium
			private String appiumLogFilePath = "";
			private String appiumDirectory = "";
			private String deviceConsoleExecutable = "";
			private String devicePlatform = "";
			private boolean mobileImageBasedTestingEnabled = false;

			// Proxy / Network
			private String sessionServerHost = "localhost";
			private int sessionServerPort = 0;
			private boolean customizeRequestTimeout = false;
			private boolean customizeRequestResponseSizeLimit = false;
			private boolean harFileGeneration = true;

			// Existing sessions
			private String existingSessionSessionId = "";
			private String existingSessionServerUrl = "";
			private String existingSessionDriverType = "";
			private String existingSessionWebSocketUrl = "";
			private String existingBrowserType = "";

			// Feature flags
			private boolean selfHealingEnabled = false;
			private boolean selfHealingMobileEnabled = false;
			private boolean timeCapsuleEnabled = false;
			private boolean flutterAppTestingEnabled = false;
			private boolean canvasTextExtractionEnabled = false;
			private boolean closedShadowDOMEnabled = false;
			private boolean terminateDriverAfterTestCase = false;
			private boolean terminateDriverAfterTestSuite = false;
			private boolean runningDebugMode = false;
			private boolean launchingDebugMode = false;
			private boolean hideHostname = false;
			private boolean playback = false;
			private boolean enhancedWaitingEnabled = true;

			// Self-healing config
			private List<String> excludedWebUIKeywordsFromSelfHealing = new ArrayList<>();
			private List<String> excludedMobileKeywordsFromSelfHealing = new ArrayList<>();

			// Misc
			private String capturedObjectsCacheFile = "";
			private Map<String, String> collectedTestDataProperties = new HashMap<>();

			// ═══════════════════════════════════════════════════════════════════
			// BUILDER METHODS - PROJECT / ENVIRONMENT
			// ═══════════════════════════════════════════════════════════════════
			/**
			 * Sets the absolute path of the project directory.
			 *
			 * @param v absolute path to the project root
			 * @return this builder, for chaining
			 */
			public Builder projectDir(String v) { this.projectDir = v; return this; }
			/**
			 * Sets the project name.
			 *
			 * @param v project name as it should appear in reports
			 * @return this builder, for chaining
			 */
			public Builder projectName(String v) { this.projectName = v; return this; }
			/**
			 * Sets the full user name running the suite.
			 *
			 * @param v human-readable user name
			 * @return this builder, for chaining
			 */
			public Builder userFullName(String v) { this.userFullName = v; return this; }
			/**
			 * Sets the host name of the executing machine.
			 *
			 * @param v host name
			 * @return this builder, for chaining
			 */
			public Builder hostName(String v) { this.hostName = v; return this; }
			/**
			 * Sets the host operating system label.
			 *
			 * @param v OS label (typically the value of {@code os.name})
			 * @return this builder, for chaining
			 */
			public Builder hostOS(String v) { this.hostOS = v; return this; }
			/**
			 * Sets the host IP address.
			 *
			 * @param v host address, IPv4 or IPv6
			 * @return this builder, for chaining
			 */
			public Builder hostAddress(String v) { this.hostAddress = v; return this; }
			/**
			 * Sets the host port.
			 *
			 * @param v TCP port; zero means unset
			 * @return this builder, for chaining
			 */
			public Builder hostPort(int v) { this.hostPort = v; return this; }
			/**
			 * Sets the application version under test.
			 *
			 * @param v version string, typically semver
			 * @return this builder, for chaining
			 */
			public Builder appVersion(String v) { this.appVersion = v; return this; }

			// ═══════════════════════════════════════════════════════════════════
			// BUILDER METHODS - EXECUTION
			// ═══════════════════════════════════════════════════════════════════
			/**
			 * Sets the absolute path of the execution source artefact.
			 *
			 * @param v path or identifier of the source executed
			 * @return this builder, for chaining
			 */
			public Builder executionSource(String v) { this.executionSource = v; return this; }
			/**
			 * Sets the human-readable name of the execution source.
			 *
			 * @param v execution source name
			 * @return this builder, for chaining
			 */
			public Builder executionSourceName(String v) { this.executionSourceName = v; return this; }
			/**
			 * Sets the unique identifier of the execution source.
			 *
			 * @param v execution source id
			 * @return this builder, for chaining
			 */
			public Builder executionSourceId(String v) { this.executionSourceId = v; return this; }
			/**
			 * Sets the description of the execution source.
			 *
			 * @param v free-form description
			 * @return this builder, for chaining
			 */
			public Builder executionSourceDescription(String v) { this.executionSourceDescription = v; return this; }
			/**
			 * Sets the executed entity (test case, suite, scenario id).
			 *
			 * @param v identifier of the executed entity
			 * @return this builder, for chaining
			 */
			public Builder executedEntity(String v) { this.executedEntity = v; return this; }
			/**
			 * Sets the execution profile.
			 *
			 * @param v profile name; {@code "default"} when nothing else is supplied
			 * @return this builder, for chaining
			 */
			public Builder executionProfile(String v) { this.executionProfile = v; return this; }
			/**
			 * Sets the running mode label.
			 *
			 * @param v running mode; {@code "NONE"} when nothing else is supplied
			 * @return this builder, for chaining
			 */
			public Builder runningMode(String v) { this.runningMode = v; return this; }
			/**
			 * Sets the default failure handling strategy.
			 *
			 * @param v strategy label, e.g. {@code "STOP_ON_FAILURE"}
			 * @return this builder, for chaining
			 */
			public Builder defaultFailureHandling(String v) { this.defaultFailureHandling = v; return this; }
			/**
			 * Sets the maximum number of failed tests tolerated before the
			 * run aborts.
			 *
			 * @param v threshold; {@code -1} means unlimited
			 * @return this builder, for chaining
			 */
			public Builder failedTestThreshold(int v) { this.failedTestThreshold = v; return this; }
			/**
			 * Sets the overriding parameters map. The contents are copied
			 * into an unmodifiable map at {@link #build()} time.
			 *
			 * @param v parameter map; may be empty but not {@code null}
			 * @return this builder, for chaining
			 */
			public Builder overridingParameters(Map<String, Object> v) { this.overridingParameters = v; return this; }
			/**
			 * Sets the list of plugin test listeners. The contents are
			 * copied into an unmodifiable list at {@link #build()} time.
			 *
			 * @param v listener class names; may be empty but not {@code null}
			 * @return this builder, for chaining
			 */
			public Builder pluginTestListeners(List<String> v) { this.pluginTestListeners = v; return this; }

			// ═══════════════════════════════════════════════════════════════════
			// BUILDER METHODS - TIMEOUTS
			// ═══════════════════════════════════════════════════════════════════
			/**
			 * Sets the global execution timeout, in seconds.
			 *
			 * @param v timeout in seconds
			 * @return this builder, for chaining
			 */
			public Builder timeout(int v) { this.timeout = v; return this; }
			/**
			 * Sets the Web element timeout, in seconds.
			 *
			 * @param v timeout in seconds
			 * @return this builder, for chaining
			 */
			public Builder elementTimeoutWeb(int v) { this.elementTimeoutWeb = v; return this; }
			/**
			 * Sets the Mobile element timeout, in seconds.
			 *
			 * @param v timeout in seconds
			 * @return this builder, for chaining
			 */
			public Builder elementTimeoutMobile(int v) { this.elementTimeoutMobile = v; return this; }
			/**
			 * Sets the Windows element timeout, in seconds.
			 *
			 * @param v timeout in seconds
			 * @return this builder, for chaining
			 */
			public Builder elementTimeoutWindows(int v) { this.elementTimeoutWindows = v; return this; }
			/**
			 * Sets the Appium new-command timeout, in seconds.
			 *
			 * @param v timeout in seconds, or {@code null} to leave it unset
			 * @return this builder, for chaining
			 */
			public Builder appiumNewCommandTimeout(Integer v) { this.appiumNewCommandTimeout = v; return this; }

			// ═══════════════════════════════════════════════════════════════════
			// BUILDER METHODS - LOGS / REPORTS
			// ═══════════════════════════════════════════════════════════════════
			/**
			 * Sets the absolute path of the logs folder.
			 *
			 * @param v absolute path to the logs folder
			 * @return this builder, for chaining
			 */
			public Builder logFolderPath(String v) { this.logFolderPath = v; return this; }
			/**
			 * Sets the absolute path of the Logback configuration file.
			 *
			 * @param v absolute path to {@code logback.xml}, or empty string for defaults
			 * @return this builder, for chaining
			 */
			public Builder logbackConfigFileLocation(String v) { this.logbackConfigFileLocation = v; return this; }
			/**
			 * Sets the absolute path of the reports folder.
			 *
			 * @param v absolute path to the reports folder
			 * @return this builder, for chaining
			 */
			public Builder reportFolder(String v) { this.reportFolder = v; return this; }

			// ═══════════════════════════════════════════════════════════════════
			// BUILDER METHODS - MOBILE / APPIUM
			// ═══════════════════════════════════════════════════════════════════
			/**
			 * Sets the absolute path of the Appium log file.
			 *
			 * @param v absolute path to the Appium log
			 * @return this builder, for chaining
			 */
			public Builder appiumLogFilePath(String v) { this.appiumLogFilePath = v; return this; }
			/**
			 * Sets the absolute path of the Appium install directory.
			 *
			 * @param v absolute path to the Appium directory
			 * @return this builder, for chaining
			 */
			public Builder appiumDirectory(String v) { this.appiumDirectory = v; return this; }
			/**
			 * Sets the absolute path of the device console executable.
			 *
			 * @param v absolute path to the device console executable
			 * @return this builder, for chaining
			 */
			public Builder deviceConsoleExecutable(String v) { this.deviceConsoleExecutable = v; return this; }
			/**
			 * Sets the device platform label.
			 *
			 * @param v platform label, typically {@code "Android"} or {@code "iOS"}
			 * @return this builder, for chaining
			 */
			public Builder devicePlatform(String v) { this.devicePlatform = v; return this; }
			/**
			 * Enables or disables image-based testing on mobile.
			 *
			 * @param v {@code true} to enable mobile image-based testing
			 * @return this builder, for chaining
			 */
			public Builder mobileImageBasedTestingEnabled(boolean v) { this.mobileImageBasedTestingEnabled = v; return this; }

			// ═══════════════════════════════════════════════════════════════════
			// BUILDER METHODS - PROXY / NETWORK
			// ═══════════════════════════════════════════════════════════════════
			/**
			 * Sets the session server host.
			 *
			 * @param v session server host, typically {@code "localhost"}
			 * @return this builder, for chaining
			 */
			public Builder sessionServerHost(String v) { this.sessionServerHost = v; return this; }
			/**
			 * Sets the session server port.
			 *
			 * @param v TCP port; zero means unset
			 * @return this builder, for chaining
			 */
			public Builder sessionServerPort(int v) { this.sessionServerPort = v; return this; }
			/**
			 * Toggles customisation of the proxy request timeout.
			 *
			 * @param v {@code true} to allow a custom request timeout
			 * @return this builder, for chaining
			 */
			public Builder customizeRequestTimeout(boolean v) { this.customizeRequestTimeout = v; return this; }
			/**
			 * Toggles customisation of the proxy request/response size limit.
			 *
			 * @param v {@code true} to allow a custom request/response size limit
			 * @return this builder, for chaining
			 */
			public Builder customizeRequestResponseSizeLimit(boolean v) { this.customizeRequestResponseSizeLimit = v; return this; }
			/**
			 * Enables or disables HAR file generation.
			 *
			 * @param v {@code true} to generate HAR files
			 * @return this builder, for chaining
			 */
			public Builder harFileGeneration(boolean v) { this.harFileGeneration = v; return this; }

			// ═══════════════════════════════════════════════════════════════════
			// BUILDER METHODS - EXISTING SESSIONS
			// ═══════════════════════════════════════════════════════════════════
			/**
			 * Sets the id of an existing session to attach to.
			 *
			 * @param v existing session id
			 * @return this builder, for chaining
			 */
			public Builder existingSessionSessionId(String v) { this.existingSessionSessionId = v; return this; }
			/**
			 * Sets the server URL of an existing session to attach to.
			 *
			 * @param v existing session server URL
			 * @return this builder, for chaining
			 */
			public Builder existingSessionServerUrl(String v) { this.existingSessionServerUrl = v; return this; }
			/**
			 * Sets the driver type of an existing session.
			 *
			 * @param v existing session driver type
			 * @return this builder, for chaining
			 */
			public Builder existingSessionDriverType(String v) { this.existingSessionDriverType = v; return this; }
			/**
			 * Sets the WebSocket URL of an existing session.
			 *
			 * @param v existing session WebSocket URL
			 * @return this builder, for chaining
			 */
			public Builder existingSessionWebSocketUrl(String v) { this.existingSessionWebSocketUrl = v; return this; }
			/**
			 * Sets the browser type of an existing session.
			 *
			 * @param v existing browser type
			 * @return this builder, for chaining
			 */
			public Builder existingBrowserType(String v) { this.existingBrowserType = v; return this; }

			// ═══════════════════════════════════════════════════════════════════
			// BUILDER METHODS - FEATURE FLAGS
			// ═══════════════════════════════════════════════════════════════════
			/**
			 * Enables or disables Web self-healing.
			 *
			 * @param v {@code true} to enable Web self-healing
			 * @return this builder, for chaining
			 */
			public Builder selfHealingEnabled(boolean v) { this.selfHealingEnabled = v; return this; }
			/**
			 * Enables or disables Mobile self-healing.
			 *
			 * @param v {@code true} to enable Mobile self-healing
			 * @return this builder, for chaining
			 */
			public Builder selfHealingMobileEnabled(boolean v) { this.selfHealingMobileEnabled = v; return this; }
			/**
			 * Enables or disables Time Capsule.
			 *
			 * @param v {@code true} to enable Time Capsule
			 * @return this builder, for chaining
			 */
			public Builder timeCapsuleEnabled(boolean v) { this.timeCapsuleEnabled = v; return this; }
			/**
			 * Enables or disables Flutter app testing.
			 *
			 * @param v {@code true} to enable Flutter app testing
			 * @return this builder, for chaining
			 */
			public Builder flutterAppTestingEnabled(boolean v) { this.flutterAppTestingEnabled = v; return this; }
			/**
			 * Enables or disables Canvas text extraction.
			 *
			 * @param v {@code true} to enable Canvas text extraction
			 * @return this builder, for chaining
			 */
			public Builder canvasTextExtractionEnabled(boolean v) { this.canvasTextExtractionEnabled = v; return this; }
			/**
			 * Enables or disables closed Shadow DOM testing.
			 *
			 * @param v {@code true} to enable closed Shadow DOM testing
			 * @return this builder, for chaining
			 */
			public Builder closedShadowDOMEnabled(boolean v) { this.closedShadowDOMEnabled = v; return this; }
			/**
			 * Whether to terminate the driver after each test case.
			 *
			 * @param v {@code true} to terminate the driver after each test case
			 * @return this builder, for chaining
			 */
			public Builder terminateDriverAfterTestCase(boolean v) { this.terminateDriverAfterTestCase = v; return this; }
			/**
			 * Whether to terminate the driver after the whole test suite.
			 *
			 * @param v {@code true} to terminate the driver after the test suite
			 * @return this builder, for chaining
			 */
			public Builder terminateDriverAfterTestSuite(boolean v) { this.terminateDriverAfterTestSuite = v; return this; }
			/**
			 * Marks the run as running in debug mode.
			 *
			 * @param v {@code true} if running in debug mode
			 * @return this builder, for chaining
			 */
			public Builder runningDebugMode(boolean v) { this.runningDebugMode = v; return this; }
			/**
			 * Marks the run as launching in debug mode.
			 *
			 * @param v {@code true} if launching in debug mode
			 * @return this builder, for chaining
			 */
			public Builder launchingDebugMode(boolean v) { this.launchingDebugMode = v; return this; }
			/**
			 * Whether to hide the host name from reports.
			 *
			 * @param v {@code true} to hide the host name
			 * @return this builder, for chaining
			 */
			public Builder hideHostname(boolean v) { this.hideHostname = v; return this; }
			/**
			 * Marks the run as a playback session.
			 *
			 * @param v {@code true} if running in playback mode
			 * @return this builder, for chaining
			 */
			public Builder playback(boolean v) { this.playback = v; return this; }
			/**
			 * Enables or disables enhanced waiting strategies.
			 *
			 * @param v {@code true} to enable enhanced waiting
			 * @return this builder, for chaining
			 */
			public Builder enhancedWaitingEnabled(boolean v) { this.enhancedWaitingEnabled = v; return this; }

			// ═══════════════════════════════════════════════════════════════════
			// BUILDER METHODS - SELF-HEALING CONFIG
			// ═══════════════════════════════════════════════════════════════════
			/**
			 * Sets the list of WebUI keywords excluded from self-healing.
			 * The contents are copied into an unmodifiable list at
			 * {@link #build()} time.
			 *
			 * @param v keyword names; may be empty but not {@code null}
			 * @return this builder, for chaining
			 */
			public Builder excludedWebUIKeywordsFromSelfHealing(List<String> v) {
				this.excludedWebUIKeywordsFromSelfHealing = v; return this;
			}
			/**
			 * Sets the list of Mobile keywords excluded from self-healing.
			 * The contents are copied into an unmodifiable list at
			 * {@link #build()} time.
			 *
			 * @param v keyword names; may be empty but not {@code null}
			 * @return this builder, for chaining
			 */
			public Builder excludedMobileKeywordsFromSelfHealing(List<String> v) {
				this.excludedMobileKeywordsFromSelfHealing = v; return this;
			}

			// ═══════════════════════════════════════════════════════════════════
			// BUILDER METHODS - MISC
			// ═══════════════════════════════════════════════════════════════════
			/**
			 * Sets the absolute path of the captured-objects cache file.
			 *
			 * @param v absolute path to the cache file
			 * @return this builder, for chaining
			 */
			public Builder capturedObjectsCacheFile(String v) { this.capturedObjectsCacheFile = v; return this; }
			/**
			 * Sets the collected test data properties. The contents are
			 * copied into an unmodifiable map at {@link #build()} time.
			 *
			 * @param v test data map; may be empty but not {@code null}
			 * @return this builder, for chaining
			 */
			public Builder collectedTestDataProperties(Map<String, String> v) {
				this.collectedTestDataProperties = v; return this;
			}

			// ═══════════════════════════════════════════════════════════════════
			// BUILD
			// ═══════════════════════════════════════════════════════════════════
			/**
			 * Builds an immutable {@link RunConfiguration} from this builder's
			 * current state.
			 *
			 * <p>Collections held by the builder are copied into unmodifiable
			 * views, so further mutations on the builder after {@code build()}
			 * have no effect on the returned instance.</p>
			 *
			 * <p>Internally, the flat builder fields are routed to the five
			 * sub-configs ({@link PathConfig}, {@link TimeoutConfig},
			 * {@link MobileConfig}, {@link NetworkConfig},
			 * {@link ExecutionConfig}) that compose the new
			 * {@link RunConfiguration}.</p>
			 *
			 * @return a new, immutable {@link RunConfiguration}
			 */
			public RunConfiguration build() { return new RunConfiguration(this); }
		}

		// ═══════════════════════════════════════════════════════════════════════
		// SUB-CONFIG 1/5 — PathConfig
		// ═══════════════════════════════════════════════════════════════════════

		/**
		 * Immutable sub-config holding all path-related settings: project
		 * root, project name, log folder, Logback configuration file
		 * location, and report folder.
		 *
		 * <p>Instances are produced by {@link Builder#build()} and exposed
		 * via {@link RunConfiguration#path()}. The legacy static getters on
		 * {@link RunConfiguration} (for example {@code getProjectDir()})
		 * delegate to this sub-config.</p>
		 *
		 * @author Julien Mer
		 * @since 2025
		 */
		public static final class PathConfig {

			private final String projectDir;
			private final String projectName;
			private final String logFolderPath;
			private final String logbackConfigFileLocation;
			private final String reportFolder;

			/**
			 * Creates an immutable {@link PathConfig}.
			 *
			 * @param projectDir                absolute path of the project root
			 * @param projectName               human-readable project name
			 * @param logFolderPath             absolute path of the logs folder
			 * @param logbackConfigFileLocation absolute path of the Logback config file
			 * @param reportFolder              absolute path of the reports folder
			 */
			public PathConfig(String projectDir,
			                  String projectName,
			                  String logFolderPath,
			                  String logbackConfigFileLocation,
			                  String reportFolder) {
				this.projectDir = projectDir;
				this.projectName = projectName;
				this.logFolderPath = logFolderPath;
				this.logbackConfigFileLocation = logbackConfigFileLocation;
				this.reportFolder = reportFolder;
			}

			/** @return absolute path of the project directory */
			public String projectDir()                { return projectDir; }

			/** @return human-readable project name */
			public String projectName()               { return projectName; }

			/** @return absolute path of the logs folder */
			public String logFolderPath()             { return logFolderPath; }

			/** @return absolute path of the Logback configuration file */
			public String logbackConfigFileLocation() { return logbackConfigFileLocation; }

			/** @return absolute path of the reports folder */
			public String reportFolder()              { return reportFolder; }
		}

		// ═══════════════════════════════════════════════════════════════════════
		// SUB-CONFIG 2/5 — TimeoutConfig
		// ═══════════════════════════════════════════════════════════════════════

		/**
		 * Immutable sub-config holding all timeout-related settings: the
		 * global execution timeout, per-platform element timeouts
		 * (Web, Mobile, Windows), and the Appium new-command timeout.
		 *
		 * <p>Instances are produced by {@link Builder#build()} and exposed
		 * via {@link RunConfiguration#timeouts()}. The legacy static getters
		 * on {@link RunConfiguration} (for example {@code getTimeOut()})
		 * delegate to this sub-config.</p>
		 *
		 * @author Julien Mer
		 * @since 2025
		 */
		public static final class TimeoutConfig {

			private final int timeout;
			private final int elementTimeoutWeb;
			private final int elementTimeoutMobile;
			private final int elementTimeoutWindows;
			private final Integer appiumNewCommandTimeout;

			/**
			 * Creates an immutable {@link TimeoutConfig}.
			 *
			 * @param timeout                 global execution timeout, in seconds
			 * @param elementTimeoutWeb       Web element timeout, in seconds
			 * @param elementTimeoutMobile    Mobile element timeout, in seconds
			 * @param elementTimeoutWindows   Windows element timeout, in seconds
			 * @param appiumNewCommandTimeout Appium new-command timeout, in seconds, or {@code null}
			 */
			public TimeoutConfig(int timeout,
			                     int elementTimeoutWeb,
			                     int elementTimeoutMobile,
			                     int elementTimeoutWindows,
			                     Integer appiumNewCommandTimeout) {
				this.timeout = timeout;
				this.elementTimeoutWeb = elementTimeoutWeb;
				this.elementTimeoutMobile = elementTimeoutMobile;
				this.elementTimeoutWindows = elementTimeoutWindows;
				this.appiumNewCommandTimeout = appiumNewCommandTimeout;
			}

			/** @return global execution timeout, in seconds */
			public int     timeout()                 { return timeout; }

			/** @return Web element timeout, in seconds */
			public int     elementTimeoutWeb()       { return elementTimeoutWeb; }

			/** @return Mobile element timeout, in seconds */
			public int     elementTimeoutMobile()    { return elementTimeoutMobile; }

			/** @return Windows element timeout, in seconds */
			public int     elementTimeoutWindows()   { return elementTimeoutWindows; }

			/** @return Appium new-command timeout, in seconds, or {@code null} if unset */
			public Integer appiumNewCommandTimeout() { return appiumNewCommandTimeout; }
		}

		// ═══════════════════════════════════════════════════════════════════════
		// SUB-CONFIG 3/5 — MobileConfig
		// ═══════════════════════════════════════════════════════════════════════

		/**
		 * Immutable sub-config holding all Mobile / Appium-related settings:
		 * Appium log file path, Appium directory, device console
		 * executable, device platform, and the image-based testing toggle.
		 *
		 * <p>Instances are produced by {@link Builder#build()} and exposed
		 * via {@link RunConfiguration#mobile()}. The legacy static getters
		 * on {@link RunConfiguration} (for example {@code getAppiumDirectory()})
		 * delegate to this sub-config.</p>
		 *
		 * @author Julien Mer
		 * @since 2025
		 */
		public static final class MobileConfig {

			private final String appiumLogFilePath;
			private final String appiumDirectory;
			private final String deviceConsoleExecutable;
			private final String devicePlatform;
			private final boolean mobileImageBasedTestingEnabled;

			/**
			 * Creates an immutable {@link MobileConfig}.
			 *
			 * @param appiumLogFilePath              absolute path of the Appium log file
			 * @param appiumDirectory                absolute path of the Appium directory
			 * @param deviceConsoleExecutable        absolute path of the device console executable
			 * @param devicePlatform                 device platform label (typically {@code "Android"} or {@code "iOS"})
			 * @param mobileImageBasedTestingEnabled whether image-based testing is enabled on mobile
			 */
			public MobileConfig(String appiumLogFilePath,
			                    String appiumDirectory,
			                    String deviceConsoleExecutable,
			                    String devicePlatform,
			                    boolean mobileImageBasedTestingEnabled) {
				this.appiumLogFilePath = appiumLogFilePath;
				this.appiumDirectory = appiumDirectory;
				this.deviceConsoleExecutable = deviceConsoleExecutable;
				this.devicePlatform = devicePlatform;
				this.mobileImageBasedTestingEnabled = mobileImageBasedTestingEnabled;
			}

			/** @return absolute path of the Appium log file */
			public String  appiumLogFilePath()              { return appiumLogFilePath; }

			/** @return absolute path of the Appium directory */
			public String  appiumDirectory()                { return appiumDirectory; }

			/** @return absolute path of the device console executable */
			public String  deviceConsoleExecutable()        { return deviceConsoleExecutable; }

			/** @return device platform label */
			public String  devicePlatform()                 { return devicePlatform; }

			/** @return whether image-based testing is enabled on mobile */
			public boolean mobileImageBasedTestingEnabled() { return mobileImageBasedTestingEnabled; }
		}

		// ═══════════════════════════════════════════════════════════════════════
		// SUB-CONFIG 4/5 — NetworkConfig
		// ═══════════════════════════════════════════════════════════════════════

		/**
		 * Immutable sub-config holding all network-related settings: the
		 * session server endpoint, the proxy customisation toggles, the
		 * HAR file generation flag, and every field needed to attach to a
		 * pre-existing browser/driver session.
		 *
		 * <p>Instances are produced by {@link Builder#build()} and exposed
		 * via {@link RunConfiguration#network()}. The legacy static getters
		 * on {@link RunConfiguration} (for example
		 * {@code getSessionServerHost()}) delegate to this sub-config.</p>
		 *
		 * @author Julien Mer
		 * @since 2025
		 */
		public static final class NetworkConfig {

			private final String sessionServerHost;
			private final int sessionServerPort;
			private final boolean customizeRequestTimeout;
			private final boolean customizeRequestResponseSizeLimit;
			private final boolean harFileGeneration;
			private final String existingSessionSessionId;
			private final String existingSessionServerUrl;
			private final String existingSessionDriverType;
			private final String existingSessionWebSocketUrl;
			private final String existingBrowserType;

			/**
			 * Creates an immutable {@link NetworkConfig}.
			 *
			 * @param sessionServerHost                 session server host
			 * @param sessionServerPort                 session server port; zero means unset
			 * @param customizeRequestTimeout           whether the proxy request timeout is customisable
			 * @param customizeRequestResponseSizeLimit whether the proxy response size limit is customisable
			 * @param harFileGeneration                 whether HAR file generation is enabled
			 * @param existingSessionSessionId          id of an existing session to attach to
			 * @param existingSessionServerUrl          server URL of an existing session
			 * @param existingSessionDriverType         driver type of an existing session
			 * @param existingSessionWebSocketUrl       WebSocket URL of an existing session
			 * @param existingBrowserType               browser type of an existing session
			 */
			public NetworkConfig(String sessionServerHost,
			                     int sessionServerPort,
			                     boolean customizeRequestTimeout,
			                     boolean customizeRequestResponseSizeLimit,
			                     boolean harFileGeneration,
			                     String existingSessionSessionId,
			                     String existingSessionServerUrl,
			                     String existingSessionDriverType,
			                     String existingSessionWebSocketUrl,
			                     String existingBrowserType) {
				this.sessionServerHost = sessionServerHost;
				this.sessionServerPort = sessionServerPort;
				this.customizeRequestTimeout = customizeRequestTimeout;
				this.customizeRequestResponseSizeLimit = customizeRequestResponseSizeLimit;
				this.harFileGeneration = harFileGeneration;
				this.existingSessionSessionId = existingSessionSessionId;
				this.existingSessionServerUrl = existingSessionServerUrl;
				this.existingSessionDriverType = existingSessionDriverType;
				this.existingSessionWebSocketUrl = existingSessionWebSocketUrl;
				this.existingBrowserType = existingBrowserType;
			}

			/** @return session server host */
			public String  sessionServerHost()                 { return sessionServerHost; }

			/** @return session server port; zero means unset */
			public int     sessionServerPort()                 { return sessionServerPort; }

			/** @return whether the proxy request timeout is customisable */
			public boolean customizeRequestTimeout()           { return customizeRequestTimeout; }

			/** @return whether the proxy response size limit is customisable */
			public boolean customizeRequestResponseSizeLimit() { return customizeRequestResponseSizeLimit; }

			/** @return whether HAR file generation is enabled */
			public boolean harFileGeneration()                 { return harFileGeneration; }

			/** @return id of an existing session to attach to, or empty string */
			public String  existingSessionSessionId()          { return existingSessionSessionId; }

			/** @return server URL of an existing session, or empty string */
			public String  existingSessionServerUrl()          { return existingSessionServerUrl; }

			/** @return driver type of an existing session, or empty string */
			public String  existingSessionDriverType()         { return existingSessionDriverType; }

			/** @return WebSocket URL of an existing session, or empty string */
			public String  existingSessionWebSocketUrl()       { return existingSessionWebSocketUrl; }

			/** @return browser type of an existing session, or empty string */
			public String  existingBrowserType()               { return existingBrowserType; }
		}

		// ═══════════════════════════════════════════════════════════════════════
		// SUB-CONFIG 5/5 — ExecutionConfig
		// ═══════════════════════════════════════════════════════════════════════

		/**
		 * Immutable sub-config holding all execution-time settings: host
		 * identity, execution source metadata, failure policy, overriding
		 * parameters, plugin test listeners, every feature flag and debug
		 * mode, the self-healing exclusion lists, and the misc captured-objects
		 * cache file and collected test data properties.
		 *
		 * <p>Instances are produced by {@link Builder#build()} and exposed
		 * via {@link RunConfiguration#execution()}. The legacy static getters
		 * on {@link RunConfiguration} (for example {@code getHostName()},
		 * {@code shouldApplySelfHealing()}) delegate to this sub-config.</p>
		 *
		 * @author Julien Mer
		 * @since 2025
		 */
		public static final class ExecutionConfig {

			private final String userFullName;
			private final String hostName;
			private final String hostOS;
			private final String hostAddress;
			private final int hostPort;
			private final String appVersion;

			private final String executionSource;
			private final String executionSourceName;
			private final String executionSourceId;
			private final String executionSourceDescription;
			private final String executedEntity;
			private final String executionProfile;
			private final String runningMode;
			private final String defaultFailureHandling;
			private final int failedTestThreshold;
			private final Map<String, Object> overridingParameters;
			private final List<String> pluginTestListeners;

			private final boolean selfHealingEnabled;
			private final boolean selfHealingMobileEnabled;
			private final boolean timeCapsuleEnabled;
			private final boolean flutterAppTestingEnabled;
			private final boolean canvasTextExtractionEnabled;
			private final boolean closedShadowDOMEnabled;
			private final boolean terminateDriverAfterTestCase;
			private final boolean terminateDriverAfterTestSuite;
			private final boolean runningDebugMode;
			private final boolean launchingDebugMode;
			private final boolean hideHostname;
			private final boolean playback;
			private final boolean enhancedWaitingEnabled;

			private final List<String> excludedWebUIKeywordsFromSelfHealing;
			private final List<String> excludedMobileKeywordsFromSelfHealing;

			private final String capturedObjectsCacheFile;
			private final Map<String, String> collectedTestDataProperties;

			/**
			 * Creates an immutable {@link ExecutionConfig}.
			 *
			 * <p>The {@code overridingParameters},
			 * {@code pluginTestListeners}, {@code excludedWebUIKeywordsFromSelfHealing},
			 * {@code excludedMobileKeywordsFromSelfHealing} and
			 * {@code collectedTestDataProperties} collections are stored as
			 * provided — callers are expected to wrap them in unmodifiable
			 * views before calling this constructor.</p>
			 *
			 * @param userFullName                          full user name running the suite
			 * @param hostName                              host name of the executing machine
			 * @param hostOS                                host OS label
			 * @param hostAddress                           host IP address
			 * @param hostPort                              host port; zero means unset
			 * @param appVersion                            application version string
			 * @param executionSource                       absolute path of the execution source
			 * @param executionSourceName                   execution source name
			 * @param executionSourceId                     execution source id
			 * @param executionSourceDescription            execution source description
			 * @param executedEntity                        executed entity identifier
			 * @param executionProfile                      execution profile
			 * @param runningMode                           running mode label
			 * @param defaultFailureHandling                default failure handling strategy
			 * @param failedTestThreshold                   failed-test threshold; {@code -1} means unlimited
			 * @param overridingParameters                  overriding parameters map (unmodifiable)
			 * @param pluginTestListeners                   plugin test listener class names (unmodifiable)
			 * @param selfHealingEnabled                    whether Web self-healing is enabled
			 * @param selfHealingMobileEnabled              whether Mobile self-healing is enabled
			 * @param timeCapsuleEnabled                    whether Time Capsule is enabled
			 * @param flutterAppTestingEnabled              whether Flutter app testing is enabled
			 * @param canvasTextExtractionEnabled           whether Canvas text extraction is enabled
			 * @param closedShadowDOMEnabled                whether closed Shadow DOM testing is enabled
			 * @param terminateDriverAfterTestCase          whether to terminate the driver after each test case
			 * @param terminateDriverAfterTestSuite         whether to terminate the driver after the test suite
			 * @param runningDebugMode                      whether the run is in debug mode
			 * @param launchingDebugMode                    whether the run is launching in debug mode
			 * @param hideHostname                          whether the host name should be hidden from reports
			 * @param playback                              whether the run is a playback session
			 * @param enhancedWaitingEnabled                whether enhanced waiting strategies are enabled
			 * @param excludedWebUIKeywordsFromSelfHealing  WebUI keywords excluded from self-healing (unmodifiable)
			 * @param excludedMobileKeywordsFromSelfHealing Mobile keywords excluded from self-healing (unmodifiable)
			 * @param capturedObjectsCacheFile              absolute path of the captured-objects cache file
			 * @param collectedTestDataProperties           collected test data properties (unmodifiable)
			 */
			public ExecutionConfig(String userFullName,
			                       String hostName,
			                       String hostOS,
			                       String hostAddress,
			                       int hostPort,
			                       String appVersion,
			                       String executionSource,
			                       String executionSourceName,
			                       String executionSourceId,
			                       String executionSourceDescription,
			                       String executedEntity,
			                       String executionProfile,
			                       String runningMode,
			                       String defaultFailureHandling,
			                       int failedTestThreshold,
			                       Map<String, Object> overridingParameters,
			                       List<String> pluginTestListeners,
			                       boolean selfHealingEnabled,
			                       boolean selfHealingMobileEnabled,
			                       boolean timeCapsuleEnabled,
			                       boolean flutterAppTestingEnabled,
			                       boolean canvasTextExtractionEnabled,
			                       boolean closedShadowDOMEnabled,
			                       boolean terminateDriverAfterTestCase,
			                       boolean terminateDriverAfterTestSuite,
			                       boolean runningDebugMode,
			                       boolean launchingDebugMode,
			                       boolean hideHostname,
			                       boolean playback,
			                       boolean enhancedWaitingEnabled,
			                       List<String> excludedWebUIKeywordsFromSelfHealing,
			                       List<String> excludedMobileKeywordsFromSelfHealing,
			                       String capturedObjectsCacheFile,
			                       Map<String, String> collectedTestDataProperties) {
				this.userFullName = userFullName;
				this.hostName = hostName;
				this.hostOS = hostOS;
				this.hostAddress = hostAddress;
				this.hostPort = hostPort;
				this.appVersion = appVersion;
				this.executionSource = executionSource;
				this.executionSourceName = executionSourceName;
				this.executionSourceId = executionSourceId;
				this.executionSourceDescription = executionSourceDescription;
				this.executedEntity = executedEntity;
				this.executionProfile = executionProfile;
				this.runningMode = runningMode;
				this.defaultFailureHandling = defaultFailureHandling;
				this.failedTestThreshold = failedTestThreshold;
				this.overridingParameters = overridingParameters;
				this.pluginTestListeners = pluginTestListeners;
				this.selfHealingEnabled = selfHealingEnabled;
				this.selfHealingMobileEnabled = selfHealingMobileEnabled;
				this.timeCapsuleEnabled = timeCapsuleEnabled;
				this.flutterAppTestingEnabled = flutterAppTestingEnabled;
				this.canvasTextExtractionEnabled = canvasTextExtractionEnabled;
				this.closedShadowDOMEnabled = closedShadowDOMEnabled;
				this.terminateDriverAfterTestCase = terminateDriverAfterTestCase;
				this.terminateDriverAfterTestSuite = terminateDriverAfterTestSuite;
				this.runningDebugMode = runningDebugMode;
				this.launchingDebugMode = launchingDebugMode;
				this.hideHostname = hideHostname;
				this.playback = playback;
				this.enhancedWaitingEnabled = enhancedWaitingEnabled;
				this.excludedWebUIKeywordsFromSelfHealing = excludedWebUIKeywordsFromSelfHealing;
				this.excludedMobileKeywordsFromSelfHealing = excludedMobileKeywordsFromSelfHealing;
				this.capturedObjectsCacheFile = capturedObjectsCacheFile;
				this.collectedTestDataProperties = collectedTestDataProperties;
			}

			/** @return full user name running the suite */
			public String              userFullName()                          { return userFullName; }

			/** @return host name of the executing machine */
			public String              hostName()                              { return hostName; }

			/** @return host OS label */
			public String              hostOS()                                { return hostOS; }

			/** @return host IP address */
			public String              hostAddress()                           { return hostAddress; }

			/** @return host port; zero means unset */
			public int                 hostPort()                              { return hostPort; }

			/** @return application version string */
			public String              appVersion()                            { return appVersion; }

			/** @return absolute path of the execution source */
			public String              executionSource()                       { return executionSource; }

			/** @return execution source name */
			public String              executionSourceName()                   { return executionSourceName; }

			/** @return execution source id */
			public String              executionSourceId()                     { return executionSourceId; }

			/** @return execution source description */
			public String              executionSourceDescription()            { return executionSourceDescription; }

			/** @return executed entity identifier */
			public String              executedEntity()                        { return executedEntity; }

			/** @return execution profile */
			public String              executionProfile()                      { return executionProfile; }

			/** @return running mode label */
			public String              runningMode()                           { return runningMode; }

			/** @return default failure handling strategy */
			public String              defaultFailureHandling()                { return defaultFailureHandling; }

			/** @return failed-test threshold; {@code -1} means unlimited */
			public int                 failedTestThreshold()                   { return failedTestThreshold; }

			/** @return overriding parameters map (unmodifiable) */
			public Map<String, Object> overridingParameters()                  { return overridingParameters; }

			/** @return plugin test listener class names (unmodifiable) */
			public List<String>        pluginTestListeners()                   { return pluginTestListeners; }

			/** @return whether Web self-healing is enabled */
			public boolean             selfHealingEnabled()                    { return selfHealingEnabled; }

			/** @return whether Mobile self-healing is enabled */
			public boolean             selfHealingMobileEnabled()              { return selfHealingMobileEnabled; }

			/** @return whether Time Capsule is enabled */
			public boolean             timeCapsuleEnabled()                    { return timeCapsuleEnabled; }

			/** @return whether Flutter app testing is enabled */
			public boolean             flutterAppTestingEnabled()              { return flutterAppTestingEnabled; }

			/** @return whether Canvas text extraction is enabled */
			public boolean             canvasTextExtractionEnabled()           { return canvasTextExtractionEnabled; }

			/** @return whether closed Shadow DOM testing is enabled */
			public boolean             closedShadowDOMEnabled()                { return closedShadowDOMEnabled; }

			/** @return whether to terminate the driver after each test case */
			public boolean             terminateDriverAfterTestCase()          { return terminateDriverAfterTestCase; }

			/** @return whether to terminate the driver after the test suite */
			public boolean             terminateDriverAfterTestSuite()         { return terminateDriverAfterTestSuite; }

			/** @return whether the run is in debug mode */
			public boolean             runningDebugMode()                      { return runningDebugMode; }

			/** @return whether the run is launching in debug mode */
			public boolean             launchingDebugMode()                    { return launchingDebugMode; }

			/** @return whether the host name should be hidden from reports */
			public boolean             hideHostname()                          { return hideHostname; }

			/** @return whether the run is a playback session */
			public boolean             playback()                              { return playback; }

			/** @return whether enhanced waiting strategies are enabled */
			public boolean             enhancedWaitingEnabled()                { return enhancedWaitingEnabled; }

			/** @return WebUI keywords excluded from self-healing (unmodifiable) */
			public List<String>        excludedWebUIKeywordsFromSelfHealing()  { return excludedWebUIKeywordsFromSelfHealing; }

			/** @return Mobile keywords excluded from self-healing (unmodifiable) */
			public List<String>        excludedMobileKeywordsFromSelfHealing() { return excludedMobileKeywordsFromSelfHealing; }

			/** @return absolute path of the captured-objects cache file */
			public String              capturedObjectsCacheFile()              { return capturedObjectsCacheFile; }

			/** @return collected test data properties (unmodifiable) */
			public Map<String, String> collectedTestDataProperties()           { return collectedTestDataProperties; }
		}
	}

	// inside ScreenOperationsConfig
	/**
	 * Tells whether the current thread is driving a remote VNC screen.
	 *
	 * <p>Equivalent to checking that {@link #screenHolder} holds a
	 * {@link VNCScreen} for the calling thread. Managers use this to
	 * decide whether to route operations through the VNC-aware
	 * proxy path.</p>
	 *
	 * @return {@code true} if the current thread's region is a
	 *         {@link VNCScreen}, {@code false} otherwise
	 */
	protected boolean isVNCMode() {
	    return screenHolder.get() instanceof VNCScreen;
	}

	/**
	 * Static counterpart of {@link #isVNCMode()} for callers that do
	 * not hold a {@link ScreenOperationsConfig} reference.
	 *
	 * @return {@code true} if the current thread's region is a
	 *         {@link VNCScreen}, {@code false} otherwise
	 */
	public static boolean isVNCModeStatic() {
	    return screenHolder.get() instanceof VNCScreen;
	}


	// ═══════════════════════════════════════════════════════════════════

	/**
	 * Default constructor: targets the local primary screen.
	 *
	 * <p>If the calling thread has no {@link #screenHolder} yet, this
	 * constructor binds a fresh {@link Screen} to it and applies the
	 * framework's performance defaults. If the thread already has a
	 * region (for example because a previous test on the same thread
	 * set it), the existing binding and settings are left in place.</p>
	 */
	// Default constructor - skip if screenHolder already initialised
	protected ScreenOperationsConfig() {
	    if (screenHolder.get() == null) {
	        screenHolder.set(new Screen());
	        applySettings();
	    }
	}

	/**
	 * VNC constructor: targets a remote screen exposed over RFB.
	 *
	 * <p>Opens a {@link VNCScreen} against the supplied host and port,
	 * binds it to the calling thread's {@link #screenHolder}, and
	 * applies the framework's performance defaults. Each test thread
	 * gets its own {@link VNCScreen}, which is the basis for the
	 * framework's parallel-session model.</p>
	 *
	 * @param host        VNC server host name or IP address
	 * @param port        VNC server TCP port
	 * @param connTimeout connection timeout, in seconds
	 * @param timeout     read timeout, in seconds, once connected
	 */
	protected ScreenOperationsConfig(String host, int port, int connTimeout, int timeout) {
	    VNCScreen vnc = VNCScreen.start(host, port, connTimeout, timeout);

	    screenHolder.set(vnc);
	    applySettings();
	}

	private void applySettings() {
		Settings.setShowActions(false);
		Settings.MoveMouseDelay = 0;
		Settings.WaitScanRate = 15;
		Settings.ObserveScanRate = 10;
		Settings.OcrTextRead = false;
		Settings.OcrTextSearch = false;
		Settings.CheckLastSeen = false;
		Settings.ClickDelay = 0;
		Settings.DelayBeforeMouseDown = 0;
		Settings.DelayAfterDrag = 0;
		Settings.ActionLogs = false;
		Settings.InfoLogs = false;
	}

}
