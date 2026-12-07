package com.oculix.framework.ocr;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * <h1>PaddleOCRHttpClient &mdash; because reading pixels is a craft.</h1>
 *
 * <p>Tesseract was invented in 1985 by Hewlett-Packard. Some of the legacy
 * interfaces this tool is asked to read date from roughly the same era and
 * are still in production today. Coincidence? No. Curse? Probably. Tesseract
 * reads those screens the way an archaeologist deciphers hieroglyphs: with
 * a lot of goodwill, modest results, and a recurring tendency to confuse
 * an "8" with a "B" &mdash; which, on certain UI labels, turns a clean test
 * into an unexplained failure at 14:37 on a Thursday for no apparent reason.</p>
 *
 * <p>PaddleOCR was developed by Baidu. Yes, that Baidu &mdash; the Chinese
 * search engine indexing the internet behind the Great Firewall built the
 * best open-source OCR engine available in 2026. The history of computing
 * is full of surprises. We stopped being amazed by them. We just ran
 * {@code pip install} and started the Flask server.</p>
 *
 * <p>This HTTP client is the glue between Java and Python. Between
 * "is the text PROCEED on screen?" and "yes, at coordinates [142, 387, 89,
 * 22], confidence 0.97, have a nice day". It starts the Python server if
 * it is not running. It retries three times because PaddleOCR takes about
 * 15 seconds to load its models at startup &mdash; 15 seconds during which
 * it is literally loading a neural network trained on millions of images
 * to read the word "PROCEED" on an 800x600 screen under a legacy Windows
 * runtime. The effort/result ratio is debatable. The result is not.</p>
 *
 * <p>{@link #findAllTextCoordinates(String, String)} deserves a note. It
 * handles the "MULTI WORD" versus "MULTIWORD" case &mdash; yes, PaddleOCR
 * can split a word in half across a space that does not exist, because
 * the OCR sees spaces the human eye does not, in fonts the original UI
 * designer picked back when "having multiple font families on the same
 * screen" still felt like progress. The method therefore compares without
 * spaces. It is not elegant. It works.</p>
 *
 * <p>{@link #shutdownServer()} exists and does nothing conclusive, because
 * Flask has no default {@code /shutdown} endpoint and adding one to an OCR
 * server felt like the kind of thing you would do "later". Later has not
 * yet arrived. The server is still running.</p>
 *
 * <p>The companion Python server is distributed via {@code pip install
 * paddleocrserver-powered} (installed automatically at build time by the
 * Maven {@code exec-maven-plugin} in the framework's {@code pom.xml}). At
 * runtime, when the server is not already listening on the configured port,
 * the client starts it via the {@code paddleocrserver-powered} console
 * script (installed in the user PATH by pip). The launch command can be
 * overridden via {@link #setServerStartCommand(String...)} &mdash; useful
 * to point at {@code python -m paddleocrserver_powered.server}, a venv
 * binary, or any custom entry point.</p>
 *
 * @author Julien Mer
 * @version 2.0
 * @since 2024
 */
public class PaddleOCRHttpClient {

    private static final Logger LOGGER = LoggerFactory.getLogger(PaddleOCRHttpClient.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    // === Configuration constants ===
    private static final String OCR_SERVER_HOST = "127.0.0.1";
    private static final int OCR_SERVER_PORT = 5000;
    private static final String OCR_SERVER_URL = "http://" + OCR_SERVER_HOST + ":" + OCR_SERVER_PORT;
    private static final int OCR_SERVER_WAIT_MS = 15000;
    private static final int CONNECTION_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 35000;
    private static final int SERVER_CHECK_TIMEOUT_MS = 2000;
    private static final int MAX_STARTUP_RETRIES = 3;
    private static final int RETRY_DELAY_MS = 3000;

    // === Server launch command ===
    // Default: `paddleocrserver-powered` (the pypi `paddleocrserver-powered`
    // installed console script entry point, in user PATH after pip install).
    // Override via setServerStartCommand(...) if needed (e.g. to use
    // `python -m paddleocrserver_powered.server` as a fallback).
    private static String[] serverStartCommand = {"paddleocrserver-powered"};

    // === Error messages ===
    private static final String MSG_SERVER_NOT_STARTED = "PaddleOCR server did not start within %d seconds";
    private static final String MSG_SERVER_START_ERROR = "Failed to start PaddleOCR server: %s";
    private static final String MSG_IMAGE_NOT_FOUND = "Image file not found: %s";
    private static final String MSG_OCR_HTTP_ERROR = "PaddleOCR HTTP call failed: %s";
    private static final String MSG_INVALID_JSON = "Invalid or empty PaddleOCR JSON response: %s";
    private static final String MSG_JSON_PARSE_ERROR = "Failed to parse PaddleOCR JSON: %s";

    private PaddleOCRHttpClient() {
        // utility class
    }

    /**
     * Overrides the default server launch command
     * ({@code python -m paddleocrserver_powered}). Useful if the pypi module
     * is exposed under a different entry point, or to point at a specific
     * Python interpreter (e.g. a venv).
     *
     * @param command tokens of the launch command (e.g. {@code "python3", "-m",
     *                "paddleocrserver_powered"})
     */
    public static void setServerStartCommand(String... command) {
        if (command != null && command.length > 0) {
            serverStartCommand = command.clone();
        }
    }

    /**
     * Ensures the PaddleOCR server is running and ready, retrying up to
     * {@value #MAX_STARTUP_RETRIES} times.
     *
     * @throws IllegalStateException if the server cannot be reached or started
     */
    public static void ensureServerRunning() {
        if (isServerAlive()) {
            LOGGER.info("[PaddleOCR] Server already running");
            return;
        }

        for (int attempt = 1; attempt <= MAX_STARTUP_RETRIES; attempt++) {
            LOGGER.info("[PaddleOCR] Startup attempt {}/{}", attempt, MAX_STARTUP_RETRIES);
            if (startServer()) {
                LOGGER.info("[PaddleOCR] Server started successfully");
                return;
            }
            if (attempt < MAX_STARTUP_RETRIES) {
                LOGGER.info("[PaddleOCR] Waiting before next attempt...");
                sleep(RETRY_DELAY_MS);
            }
        }

        throw new IllegalStateException(String.format(MSG_SERVER_NOT_STARTED, OCR_SERVER_WAIT_MS / 1000));
    }

    private static boolean startServer() {
        try {
            ProcessBuilder pb = new ProcessBuilder(serverStartCommand);
            pb.redirectErrorStream(true);

            File logFile = new File("paddleocr_server.log");
            pb.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile));

            Process process = pb.start();
            LOGGER.info("[PaddleOCR] Server starting ({}), waiting {} seconds...",
                    String.join(" ", serverStartCommand), OCR_SERVER_WAIT_MS / 1000);
            sleep(OCR_SERVER_WAIT_MS);

            if (!process.isAlive()) {
                LOGGER.warn("[PaddleOCR] Server process exited prematurely. " +
                        "Is `paddleocrserver-powered` installed? Try: pip install --user paddleocrserver-powered");
                return false;
            }

            return isServerAlive();
        } catch (Exception e) {
            LOGGER.warn(String.format(MSG_SERVER_START_ERROR, e.getMessage()));
            return false;
        }
    }

    /**
     * Checks if the PaddleOCR server is alive and ready.
     *
     * @return true if the server responds with {@code "status":"ready"}
     */
    public static boolean isServerAlive() {
        return isServerAlive(SERVER_CHECK_TIMEOUT_MS);
    }

    /**
     * Checks if the PaddleOCR server is alive with a custom timeout.
     *
     * @param timeoutMs request timeout in milliseconds
     * @return true if the server responds with {@code "status":"ready"}
     */
    public static boolean isServerAlive(int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(OCR_SERVER_URL + "/status");
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestMethod("GET");

            if (conn.getResponseCode() == 200) {
                try (InputStream in = conn.getInputStream();
                     BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String response = reader.lines().collect(Collectors.joining("\n"));
                    return response.contains("\"status\":\"ready\"");
                }
            }
        } catch (Exception ignored) {
            // silently swallowed for routine checks
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return false;
    }

    /**
     * Returns server status and uptime as a map.
     *
     * @return map with at least {@code status} and {@code uptime} keys;
     *         {@code status="offline"} when unreachable
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> getServerInfo() {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(OCR_SERVER_URL + "/status");
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(SERVER_CHECK_TIMEOUT_MS);
            conn.setReadTimeout(SERVER_CHECK_TIMEOUT_MS);
            conn.setRequestMethod("GET");

            if (conn.getResponseCode() == 200) {
                try (InputStream in = conn.getInputStream();
                     BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String response = reader.lines().collect(Collectors.joining("\n"));
                    return MAPPER.readValue(response, Map.class);
                }
            }
        } catch (Exception e) {
            LOGGER.info("[PaddleOCR] Could not fetch server info: {}", e.getMessage());
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return Map.of("status", "offline", "uptime", 0);
    }

    /**
     * Parses detected texts from a PaddleOCR JSON response.
     *
     * @param json PaddleOCR JSON response
     * @return list of detected texts (empty if parsing fails)
     */
    public static List<String> parseTextFromOCRResponse(String json) {
        List<String> texts = new ArrayList<>();

        if (json == null || json.trim().isEmpty()) {
            LOGGER.warn("[PaddleOCR] Empty or null response");
            return texts;
        }

        try {
            JsonNode root = MAPPER.readTree(json);

            if (!root.path("success").asBoolean(false)) {
                String errorMsg = root.path("error").asText("Unknown error");
                LOGGER.warn(String.format(MSG_INVALID_JSON, errorMsg));
                return texts;
            }

            JsonNode results = root.path("results");
            if (results.isArray()) {
                for (JsonNode item : results) {
                    String text = item.path("text").asText("").trim();
                    if (!text.isEmpty()) {
                        texts.add(text);
                    }
                }
            }

            LOGGER.info("[PaddleOCR] {} text(s) detected", texts.size());
        } catch (Exception e) {
            LOGGER.warn(String.format(MSG_JSON_PARSE_ERROR, e.getMessage()));
        }
        return texts;
    }

    /**
     * Parses texts with their confidence scores.
     *
     * @param json PaddleOCR JSON response
     * @return map of detected text &rarr; confidence score
     */
    public static Map<String, Double> parseTextWithConfidence(String json) {
        Map<String, Double> textConfidenceMap = new HashMap<>();
        try {
            JsonNode root = MAPPER.readTree(json);
            if (!root.path("success").asBoolean(false)) {
                return textConfidenceMap;
            }
            JsonNode results = root.path("results");
            if (results.isArray()) {
                for (JsonNode item : results) {
                    String text = item.path("text").asText("").trim();
                    double confidence = item.path("confidence").asDouble(0.0);
                    if (!text.isEmpty()) {
                        textConfidenceMap.put(text, confidence);
                    }
                }
            }
            LOGGER.info("[PaddleOCR] {} text(s) with confidence extracted", textConfidenceMap.size());
        } catch (Exception e) {
            LOGGER.warn("[PaddleOCR] Confidence parsing error: {}", e.getMessage());
        }
        return textConfidenceMap;
    }

    /**
     * Recognises text in an image via PaddleOCR.
     *
     * @param imagePath path to the image
     * @return raw JSON response from the server (or an error JSON if the call fails)
     */
    public static String recognize(String imagePath) {
        if (imagePath == null || imagePath.trim().isEmpty()) {
            LOGGER.warn("[PaddleOCR] Empty or null image path");
            return createErrorResponse("Invalid image path");
        }

        File imageFile = new File(imagePath.trim());
        if (!imageFile.exists()) {
            String errorMsg = String.format(MSG_IMAGE_NOT_FOUND, imagePath);
            LOGGER.warn(errorMsg);
            return createErrorResponse("Image not found: " + imagePath);
        }

        if (!imageFile.canRead()) {
            LOGGER.warn("[PaddleOCR] Cannot read image file: {}", imagePath);
            return createErrorResponse("Cannot read image file");
        }

        if (!isServerAlive()) {
            LOGGER.info("[PaddleOCR] Server not detected, attempting startup...");
            ensureServerRunning();
        }

        return performOCRRequest(imagePath);
    }

    /**
     * Finds the coordinates of a text occurrence in a PaddleOCR JSON response.
     *
     * @param json       PaddleOCR JSON response
     * @param searchText text to search (case-insensitive)
     * @return {@code [x, y, width, height]} or {@code null} if not found
     */
    public static int[] findTextCoordinates(String json, String searchText) {
        try {
            JsonNode root = MAPPER.readTree(json);
            if (!root.path("success").asBoolean(false)) {
                return null;
            }
            JsonNode results = root.path("results");
            if (!results.isArray()) {
                return null;
            }

            for (JsonNode item : results) {
                String text = item.path("text").asText("");
                if (text.toLowerCase().contains(searchText.toLowerCase())) {
                    JsonNode bbox = item.path("bbox");
                    if (bbox.isArray()) {
                        return computeBoundingRect(bbox);
                    }
                }
            }
        } catch (Exception e) {
            LOGGER.warn("[PaddleOCR] findTextCoordinates failed: {}", e.getMessage());
        }
        return null;
    }

    /**
     * Returns all bounding rectangles of a given text in a PaddleOCR JSON response.
     * Handles the "MULTI WORD" vs "MULTIWORD" case by comparing without whitespace.
     *
     * @param json       PaddleOCR JSON response
     * @param searchText text to search (case-insensitive)
     * @return list of {@code [x, y, width, height]} rectangles
     */
    public static List<int[]> findAllTextCoordinates(String json, String searchText) {
        List<int[]> matches = new ArrayList<>();
        try {
            JsonNode root = MAPPER.readTree(json);
            if (!root.path("success").asBoolean(false)) {
                return matches;
            }
            JsonNode results = root.path("results");
            if (!results.isArray()) {
                return matches;
            }

            String searchNoSpace = searchText.toLowerCase().replaceAll("\\s", "");

            for (JsonNode item : results) {
                String text = item.path("text").asText("");
                String textNoSpace = text.toLowerCase().replaceAll("\\s", "");

                boolean isMatch = textNoSpace.contains(searchNoSpace)
                        || (text.length() >= 5 && searchNoSpace.contains(textNoSpace));

                if (isMatch) {
                    JsonNode bbox = item.path("bbox");
                    if (bbox.isArray()) {
                        int[] rect = computeBoundingRect(bbox);
                        if (rect != null) {
                            matches.add(rect);
                        }
                    }
                }
            }

            if (!matches.isEmpty()) {
                LOGGER.info("[PaddleOCR] {} occurrence(s) found for '{}'", matches.size(), searchText);
            } else {
                LOGGER.warn("[PaddleOCR] No match for '{}'", searchText);
            }
        } catch (Exception e) {
            LOGGER.warn("[PaddleOCR] findAllTextCoordinates failed: {}", e.getMessage());
        }
        return matches;
    }

    /**
     * Computes the smallest axis-aligned bounding rectangle covering all bbox points.
     */
    private static int[] computeBoundingRect(JsonNode bbox) {
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        for (JsonNode point : bbox) {
            if (point.isArray() && point.size() >= 2) {
                int px = point.get(0).asInt();
                int py = point.get(1).asInt();
                minX = Math.min(minX, px);
                minY = Math.min(minY, py);
                maxX = Math.max(maxX, px);
                maxY = Math.max(maxY, py);
            }
        }
        if (minX == Integer.MAX_VALUE) {
            return null;
        }
        return new int[]{minX, minY, maxX - minX, maxY - minY};
    }

    private static String performOCRRequest(String imagePath) {
        HttpURLConnection connection = null;
        try {
            URL url = new URL(OCR_SERVER_URL + "/ocr");
            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            connection.setRequestProperty("Accept", "application/json");
            connection.setConnectTimeout(CONNECTION_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setDoOutput(true);
            connection.setDoInput(true);

            ObjectNode payload = MAPPER.createObjectNode();
            payload.put("image_path", imagePath);
            byte[] jsonPayload = MAPPER.writeValueAsBytes(payload);

            try (OutputStream os = connection.getOutputStream()) {
                os.write(jsonPayload);
                os.flush();
            }

            int responseCode = connection.getResponseCode();
            InputStream responseStream = (responseCode >= 200 && responseCode < 300)
                    ? connection.getInputStream()
                    : connection.getErrorStream();

            if (responseStream == null) {
                return createErrorResponse("No response from server, code: " + responseCode);
            }

            try (BufferedReader reader = new BufferedReader(new InputStreamReader(responseStream, StandardCharsets.UTF_8))) {
                StringBuilder response = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    response.append(line);
                }
                String result = response.toString();

                if (responseCode >= 200 && responseCode < 300) {
                    LOGGER.info("[PaddleOCR] OCR request succeeded for: {}", new File(imagePath).getName());
                } else if (responseCode == 408) {
                    LOGGER.warn("[PaddleOCR] OCR timeout (image too complex or server overloaded)");
                } else if (responseCode == 429) {
                    LOGGER.warn("[PaddleOCR] Rate limit exceeded");
                } else {
                    LOGGER.warn("[PaddleOCR] Server error (code {}): {}", responseCode, result);
                }
                return result;
            }
        } catch (Exception e) {
            String errorMsg = String.format(MSG_OCR_HTTP_ERROR, e.getMessage());
            LOGGER.warn(errorMsg);
            return createErrorResponse("HTTP Exception: " + e.getMessage());
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static String createErrorResponse(String message) {
        try {
            ObjectNode error = MAPPER.createObjectNode();
            error.put("success", false);
            error.put("error", message);
            error.putArray("results");
            return MAPPER.writeValueAsString(error);
        } catch (Exception e) {
            return "{\"success\":false,\"error\":\"" + message.replace("\"", "\\\"") + "\",\"results\":[]}";
        }
    }

    /**
     * Convenience method: recognises and returns parsed texts in one call.
     *
     * @param imagePath path to the image
     * @return list of detected texts
     */
    public static List<String> recognizeAndParseTexts(String imagePath) {
        String jsonResponse = recognize(imagePath);
        return parseTextFromOCRResponse(jsonResponse);
    }

    /**
     * No-op shutdown helper. The PaddleOCR server has no default
     * {@code /shutdown} endpoint; stop it via {@code docker compose down}
     * or Ctrl+C on its terminal.
     */
    public static void shutdownServer() {
        if (!isServerAlive()) {
            LOGGER.info("[PaddleOCR] Server already stopped");
            return;
        }
        LOGGER.info("[PaddleOCR] Manual shutdown required " +
                "(Ctrl+C on server terminal or 'docker compose down')");
    }

    /**
     * Prints OCR quality statistics from a PaddleOCR JSON response.
     *
     * @param json PaddleOCR JSON response
     */
    public static void printOCRStats(String json) {
        try {
            JsonNode root = MAPPER.readTree(json);
            if (!root.path("success").asBoolean(false)) {
                LOGGER.info("[PaddleOCR] No stats available (OCR failed)");
                return;
            }
            JsonNode results = root.path("results");
            if (!results.isArray()) {
                return;
            }

            int total = results.size();
            int highConf = 0;
            int mediumConf = 0;
            int lowConf = 0;
            for (JsonNode item : results) {
                double conf = item.path("confidence").asDouble(0.0);
                if (conf >= 0.9) {
                    highConf++;
                } else if (conf >= 0.7) {
                    mediumConf++;
                } else {
                    lowConf++;
                }
            }

            LOGGER.info("PaddleOCR statistics:");
            LOGGER.info("  Total texts      : {}", total);
            LOGGER.info("  High confidence  : {} (>=90%)", highConf);
            LOGGER.info("  Medium confidence: {} (70-90%)", mediumConf);
            LOGGER.info("  Low confidence   : {} (<70%)", lowConf);
            JsonNode timeNode = root.path("recognition_time");
            if (!timeNode.isMissingNode()) {
                LOGGER.info("  Recognition time : {}s", String.format("%.2f", timeNode.asDouble(0.0)));
            }
        } catch (Exception e) {
            LOGGER.info("[PaddleOCR] Stats error: {}", e.getMessage());
        }
    }

    private static void sleep(long milliseconds) {
        try {
            Thread.sleep(milliseconds);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.warn("[PaddleOCR] Sleep interrupted: {}", e.getMessage());
        }
    }
}
