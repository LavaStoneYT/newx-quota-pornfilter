package app.morphe.extension.newx.pornfilter;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Model clients for the porn-trigger filter.
 *
 * <ul>
 *   <li>Text/images: Google AI Studio {@code gemini-decision-1} through the Gemini Decisions API
 *       ({@code POST /v1beta/decisions}); the model's native per-question probability is read from
 *       {@code answers.porn.noul}.</li>
 *   <li>Fallback for error/timeout/429/5xx, and video/animated GIF scanning:
 *       Cloudflare Workers AI {@code @cf/cloudflare/clef} and {@code @cf/cloudflare/clef-omni}
 *       via the REST inference endpoint, using the same decision question schema.</li>
 * </ul>
 *
 * <p>Every request uses short timeouts; failures return null so the caller can fail closed with
 * backoff. Credentials are never logged.
 */
final class PornFilterHttp {

    private static final String TAG = "NewXPornFilterHttp";
    private static final String QUESTION_ID = "porn";
    private static final String QUESTION_INSTRUCTIONS =
            "Could this be a porn trigger (explicit, nude or sexually suggestive)?";
    private static final int CONNECT_TIMEOUT_MS = 4000;
    private static final int READ_TIMEOUT_MS = 8000;
    private static final int MAX_RESPONSE_BYTES = 1 << 20;

    private PornFilterHttp() {
    }

    /** One content block of a decision request: text, image bytes, or video bytes. */
    static final class Block {
        final String type;
        final String text;
        final byte[] data;
        final String mimeType;

        private Block(String type, String text, byte[] data, String mimeType) {
            this.type = type;
            this.text = text;
            this.data = data;
            this.mimeType = mimeType;
        }

        static Block text(String text) {
            return new Block("text", text, null, null);
        }

        static Block image(byte[] data, String mimeType) {
            return new Block("image", null, data, mimeType);
        }

        static Block video(byte[] data, String mimeType) {
            return new Block("video", null, data, mimeType);
        }
    }

    /** Native P(yes) from gemini-decision-1; null on failure. */
    static Double geminiDecide(String apiKey, List<Block> blocks) {
        try {
            JSONObject body = new JSONObject();
            body.put("model", "gemini-decision-1");
            JSONArray input = new JSONArray();
            for (Block block : blocks) {
                JSONObject part = new JSONObject();
                part.put("type", block.type);
                if (block.text != null) {
                    part.put("text", block.text);
                } else {
                    part.put("data", base64(block.data));
                    part.put("mime_type", block.mimeType);
                }
                input.put(part);
            }
            body.put("input", input);
            body.put("questions", questions());
            String response = post(
                    "https://generativelanguage.googleapis.com/v1beta/decisions?key=" + apiKey,
                    body.toString());
            if (response == null) return null;
            JSONObject parsed = new JSONObject(response);
            JSONObject answers = parsed.optJSONObject("answers");
            if (answers == null) return null;
            JSONObject answer = answers.optJSONObject(QUESTION_ID);
            if (answer == null) return null;
            double pYes = answer.optDouble("noul", Double.NaN);
            return Double.isNaN(pYes) ? null : pYes;
        } catch (Throwable error) {
            Log.e(TAG, "gemini decision failed", error);
            return null;
        }
    }

    /** Native P(yes) from a Cloudflare clef family model; null on failure. */
    static Double clefDecide(
            String account,
            String token,
            String modelId,
            List<Block> blocks
    ) {
        try {
            JSONObject body = new JSONObject();
            body.put("model", modelId.substring(modelId.lastIndexOf('/') + 1));
            boolean media = false;
            for (Block block : blocks) {
                if (block.data != null) {
                    media = true;
                    break;
                }
            }
            if (media) {
                // Media-bearing state uses the typed block form (mirrors the Decisions API).
                JSONArray state = new JSONArray();
                for (Block block : blocks) {
                    JSONObject part = new JSONObject();
                    part.put("type", block.type);
                    if (block.text != null) {
                        part.put("text", block.text);
                    } else {
                        part.put("data", base64(block.data));
                        part.put("mime_type", block.mimeType);
                    }
                    state.put(part);
                }
                body.put("state", state);
            } else {
                StringBuilder joined = new StringBuilder();
                for (Block block : blocks) {
                    if (block.text != null) {
                        if (joined.length() > 0) joined.append('\n');
                        joined.append(block.text);
                    }
                }
                body.put("state", joined.toString());
            }
            body.put("questions", questions());
            String response = post(
                    "https://api.cloudflare.com/client/v4/accounts/" + account
                            + "/ai/run/" + modelId,
                    body.toString(),
                    "Bearer " + token);
            if (response == null) return null;
            JSONObject parsed = new JSONObject(response);
            JSONObject result = parsed.optJSONObject("result");
            if (result == null) {
                Log.e(TAG, "clef decision failed: " + safeErrorSummary(parsed));
                return null;
            }
            JSONObject answers = result.optJSONObject("answers");
            if (answers == null) {
                JSONObject responseNode = result.optJSONObject("response");
                answers = responseNode == null ? null : responseNode.optJSONObject("answers");
            }
            if (answers == null) return null;
            JSONObject answer = answers.optJSONObject(QUESTION_ID);
            if (answer == null) return null;
            double pYes = answer.optDouble("noul", Double.NaN);
            if (Double.isNaN(pYes)) {
                pYes = answer.optDouble("probability", Double.NaN);
            }
            return Double.isNaN(pYes) ? null : pYes;
        } catch (Throwable error) {
            Log.e(TAG, "clef decision failed", error);
            return null;
        }
    }

    private static JSONObject questions() throws JSONException {
        JSONObject question = new JSONObject();
        question.put("type", "noul");
        question.put("instructions", QUESTION_INSTRUCTIONS);
        JSONObject questions = new JSONObject();
        questions.put(QUESTION_ID, question);
        return questions;
    }

    /** Downloads bytes (bounded); null on failure or when the body exceeds the cap. */
    static byte[] download(String url, int maxBytes) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setInstanceFollowRedirects(true);
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                Log.e(TAG, "download failed with status " + status + " for media");
                return null;
            }
            try (InputStream stream = connection.getInputStream()) {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int read;
                while ((read = stream.read(chunk)) > 0) {
                    buffer.write(chunk, 0, read);
                    if (buffer.size() > maxBytes) {
                        Log.e(TAG, "media exceeds scan size cap; giving up");
                        return null;
                    }
                }
                return buffer.toByteArray();
            }
        } catch (IOException error) {
            Log.e(TAG, "download failed", error);
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String post(String url, String json) {
        return post(url, json, null);
    }

    private static String post(String url, String json, String bearer) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            if (bearer != null) {
                connection.setRequestProperty("Authorization", bearer);
            }
            try (OutputStream output = connection.getOutputStream()) {
                output.write(json.getBytes(StandardCharsets.UTF_8));
            }
            int status = connection.getResponseCode();
            InputStream stream = status >= 200 && status < 300
                    ? connection.getInputStream()
                    : connection.getErrorStream();
            String body = stream == null ? null : readAll(stream);
            if (status < 200 || status >= 300) {
                Log.e(TAG, "decision request failed with status " + status);
                return null;
            }
            return body;
        } catch (IOException error) {
            Log.e(TAG, "decision request failed", error);
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String readAll(InputStream stream) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        while ((read = stream.read(chunk)) > 0) {
            buffer.write(chunk, 0, read);
            if (buffer.size() > MAX_RESPONSE_BYTES) break;
        }
        return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String safeErrorSummary(JSONObject parsed) {
        JSONArray errors = parsed == null ? null : parsed.optJSONArray("errors");
        return errors == null ? "unknown" : errors.toString();
    }

    private static String base64(byte[] data) {
        return android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP);
    }
}
