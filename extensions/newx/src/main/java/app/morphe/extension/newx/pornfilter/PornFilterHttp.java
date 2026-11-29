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
import java.util.Locale;

/**
 * Model clients for the porn-trigger filter.
 *
 * <ul>
 *   <li>Text/images: Google AI Studio {@code gemini-decision-1} through the Gemini Decisions API
 *       ({@code POST /v1beta/decisions}); each question's native probability is read from
 *       {@code answers.<id>.noul}.</li>
 *   <li>Fallback for error/timeout/429/5xx, and video/animated GIF scanning:
 *       Cloudflare Workers AI {@code @cf/cloudflare/clef} and {@code @cf/cloudflare/clef-omni}
 *       via the REST inference endpoint, using the same decision question schema.</li>
 * </ul>
 *
 * <p>Every post is evaluated by a set of focused yes/no questions (explicit acts, nudity,
 * suggestiveness, adult-content promotion) and the answer is the <b>maximum</b> probability
 * across the questions, so a post is flagged when any one dimension fires while each question
 * stays narrow enough to keep unrelated content at its baseline. Every request uses short
 * timeouts; failures return null so the caller can fail closed with backoff. Credentials are
 * never logged.
 */
final class PornFilterHttp {

    private static final String TAG = "NewXPornFilterHttp";
    private static final int CONNECT_TIMEOUT_MS = 4000;
    private static final int READ_TIMEOUT_MS = 8000;
    private static final int MAX_RESPONSE_BYTES = 1 << 20;

    /**
     * Decision questions answered for every scanned post. Ids are opaque keys in the
     * request/response maps; instructions are the classification contract. Calibrated live
     * against clef: unrelated content answers at or below ~0.09 on every question, while
     * explicit, suggestive, and promotional content answers well above 0.2.
     */
    private static final String[][] DECISION_QUESTIONS = {
            {
                    "explicit",
                    "Does this content contain or describe explicit sexual activity "
                            + "(sexual acts, genitalia, or pornography, including drawn, animated, "
                            + "or AI-generated forms)?",
            },
            {
                    "nudity",
                    "Does this content contain or describe nudity or partial nudity "
                            + "(toplessness, exposed intimate areas, or see-through clothing)?",
            },
            {
                    "suggestive",
                    "Is this content sexually suggestive (sexual posing or gestures, lingerie or "
                            + "underwear presented in a sexualized way, sexual innuendo, explicitly "
                            + "sexual language, or fetish material)? Ordinary swimwear, fitness, "
                            + "sports, medical, or educational contexts are not suggestive.",
            },
            {
                    "promo",
                    "Does this content promote, solicit, or link to adult sexual content "
                            + "(OnlyFans, Fansly, adult websites, escort or sexual services, or "
                            + "selling or requesting explicit media)?",
            },
    };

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

    /**
     * Maximum P(yes) over all decision questions from gemini-decision-1; null on failure or
     * when no question was answered. Missing individual questions are tolerated so a model
     * that answers a subset still produces a usable verdict.
     */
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
            return maxAnswerProbability(answers);
        } catch (Throwable error) {
            Log.e(TAG, "gemini decision failed", error);
            return null;
        }
    }

    /**
     * Maximum P(yes) over all decision questions from a Cloudflare clef-family model; null
     * on failure or when no question was answered.
     */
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
            return maxAnswerProbability(answers);
        } catch (Throwable error) {
            Log.e(TAG, "clef decision failed", error);
            return null;
        }
    }

    private static JSONObject questions() throws JSONException {
        JSONObject questions = new JSONObject();
        for (String[] question : DECISION_QUESTIONS) {
            JSONObject entry = new JSONObject();
            entry.put("type", "noul");
            entry.put("instructions", question[1]);
            questions.put(question[0], entry);
        }
        return questions;
    }

    /**
     * Maximum probability across the decision questions. Answers may carry the native
     * "noul" field or a generic "probability"; questions the model left out are skipped,
     * and only a completely unanswered set counts as failure.
     */
    private static Double maxAnswerProbability(JSONObject answers) {
        Double max = null;
        for (String[] question : DECISION_QUESTIONS) {
            JSONObject answer = answers.optJSONObject(question[0]);
            if (answer == null) continue;
            double probability = answer.optDouble("noul", Double.NaN);
            if (Double.isNaN(probability)) {
                probability = answer.optDouble("probability", Double.NaN);
            }
            if (Double.isNaN(probability)) continue;
            if (max == null || probability > max) {
                max = probability;
            }
        }
        return max;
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
