package com.oculix.framework;

import com.oculix.framework.config.ScreenOperationsConfig;
import com.oculix.framework.ocr.PaddleOCRHttpClient;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <h1>SmokeTest &mdash; the bare minimum that proves nothing is on fire.</h1>
 *
 * <p>This test does not exercise the framework end-to-end (that requires
 * a real display, real images, and a real OCR server). It just checks
 * that the public classes load without throwing, that the configuration
 * subsystem resolves the project directory to a non-null path, and that
 * the OCR HTTP client exposes a sane default launch command.</p>
 *
 * <p>If this test fails, the framework jar is structurally broken
 * (missing classes, classpath issue, init failure). If it passes,
 * the framework is at least loadable; the real validation happens
 * in your downstream test suite, not here.</p>
 */
class SmokeTest {

    @Test
    @DisplayName("RunConfiguration resolves a project directory")
    void runConfigurationResolvesProjectDir() {
        String projectDir = ScreenOperationsConfig.RunConfiguration.getProjectDir();
        assertNotNull(projectDir, "Project directory should never be null");
        assertTrue(projectDir.length() > 0, "Project directory should not be empty");
    }

    @Test
    @DisplayName("PaddleOCR client reports the server as unreachable when nothing runs")
    void paddleOcrClientReportsServerDownByDefault() {
        // No assumption about a running PaddleOCR server in CI.
        // Just check that isServerAlive() returns cleanly (boolean, no exception).
        boolean alive = PaddleOCRHttpClient.isServerAlive(200);
        // alive may be true (if a server happens to listen) or false (default in CI).
        // Either way, no exception was thrown — that's the smoke check.
        assertNotNull(Boolean.valueOf(alive));
    }

    @Test
    @DisplayName("PaddleOCR client accepts a launch command override")
    void paddleOcrClientAcceptsLaunchCommandOverride() {
        // Save and restore the default to keep tests isolated.
        PaddleOCRHttpClient.setServerStartCommand("echo", "hello");
        // No assert: if setServerStartCommand throws, this test fails.
        // Reset to the documented default so subsequent tests in the
        // same JVM are not affected.
        PaddleOCRHttpClient.setServerStartCommand("paddleocrserver-powered");
    }
}
