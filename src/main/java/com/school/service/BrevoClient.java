package com.school.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Sends one email through the Brevo transactional API (POST {baseUrl}/smtp/email, header "api-key").
 * No Spring code in here on purpose, so it can be tested on its own (see src/test-manual/BrevoClientTest.java).
 * Brevo needs the sender address to be verified in your Brevo account (Senders, Domains and Dedicated IPs).
 */
public final class BrevoClient {
    /** Failure with a sentence that is safe to show to the user. The API key is never part of it. */
    public static final class SendException extends Exception {
        public final int status;
        public SendException(int status, String userMessage) { super(userMessage); this.status = status; }
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern IP_WORD = Pattern.compile("\\bip\\b");
    private static final int ATTEMPTS = 3;
    private final String apiKey;
    private final String baseUrl;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public BrevoClient(String apiKey, String baseUrl) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    public boolean configured() { return !apiKey.isEmpty(); }

    /** Sender display name without line breaks, quotes or angle brackets. */
    public static String cleanName(String name) {
        return name == null ? "" : name.replaceAll("[\\r\\n\"<>\\\\]", " ").replaceAll("\\s+", " ").trim();
    }

    private static Map<String, Object> person(String email, String name) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (name != null && !name.isEmpty()) m.put("name", name);
        m.put("email", email.trim());
        return m;
    }

    /** Returns the Brevo messageId. cc, replyTo, fileName and file are optional. */
    public String send(String fromName, String fromEmail, String to, String cc, String replyTo, String subject,
                       String html, String fileName, byte[] file) throws SendException {
        if (!configured())
            throw new SendException(0, "Email is not set up. Add BREVO_API_KEY to the .env file and restart");
        if (fromEmail == null || fromEmail.isBlank())
            throw new SendException(0, "Email is not set up. Add MAIL_FROM_EMAIL (a sender verified in Brevo) to the .env file and restart");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sender", person(fromEmail, cleanName(fromName)));
        body.put("to", List.of(person(to, null)));
        if (cc != null && !cc.isBlank()) body.put("cc", List.of(person(cc, null)));
        if (replyTo != null && !replyTo.isBlank()) body.put("replyTo", person(replyTo, null));
        body.put("subject", subject);
        body.put("htmlContent", html);
        if (file != null) {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("name", fileName);
            a.put("content", Base64.getEncoder().encodeToString(file));
            List<Map<String, Object>> list = new ArrayList<>();
            list.add(a);
            body.put("attachment", list);
        }
        String payload;
        try { payload = JSON.writeValueAsString(body); }
        catch (Exception e) { throw new SendException(0, "Email could not be prepared"); }

        for (int attempt = 1; ; attempt++) {
            HttpResponse<String> res;
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/smtp/email"))
                        .timeout(Duration.ofSeconds(30))
                        .header("api-key", apiKey)
                        .header("Accept", "application/json")
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8)).build();
                res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new SendException(0, "Email sending was interrupted. Please try again");
            } catch (Exception e) {
                throw new SendException(0, "Could not reach the email service (Brevo). Check the internet connection");
            }
            int code = res.statusCode();
            if (code / 100 == 2) {
                try { return JSON.readTree(res.body()).path("messageId").asText(""); } catch (Exception e) { return ""; }
            }
            String message = "";
            try { message = JSON.readTree(res.body()).path("message").asText(""); }
            catch (Exception ignored) { /* body was not JSON */ }
            boolean quota = isQuota(message);
            if (code == 429 && !quota && attempt < ATTEMPTS) {
                sleep(retryMillis(res.headers().firstValue("retry-after")
                        .orElse(res.headers().firstValue("x-sib-ratelimit-reset").orElse(null)), attempt));
                continue;
            }
            throw new SendException(code, explain(code, message, quota));
        }
    }

    private static boolean isQuota(String message) {
        String m = message == null ? "" : message.toLowerCase();
        return m.contains("daily") || m.contains("credit") || m.contains("quota");
    }

    private static long retryMillis(String header, int attempt) {
        try { return Math.min(5000, Math.max(200, (long) (Double.parseDouble(header.trim()) * 1000))); }
        catch (Exception e) { return 1000L * attempt; }
    }

    private static void sleep(long ms) throws SendException {
        try { Thread.sleep(ms); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new SendException(0, "Email sending was interrupted. Please try again"); }
    }

    private static String explain(int code, String message, boolean quota) {
        String m = message == null ? "" : message.toLowerCase();
        if (quota) return "The sending limit of your Brevo plan is reached (free plan: 300 emails a day). Try again later or upgrade the plan";
        if (code == 401) {
            if (m.contains("ip address") || IP_WORD.matcher(m).find())
                return "Brevo blocked this server's IP address. In Brevo open Security > Authorized IPs and add the IP of this server, or deactivate IP blocking";
            return "Brevo did not accept the API key. Check BREVO_API_KEY in the .env file (it starts with xkeysib-)";
        }
        if (code == 403)
            return "Brevo refused the request. Your Brevo account may not be activated yet, or the API key has no permission to send email";
        if (code == 400 && m.contains("sender"))
            return "Brevo does not accept this sender. In Brevo open Senders, Domains and Dedicated IPs, add the address from MAIL_FROM_EMAIL as a sender"
                 + " and enter the 6-digit code Brevo emails to it";
        if (code == 429) return "Too many emails at once. Please try again in a minute";
        if (code >= 500) return "The email service (Brevo) is having problems. Please try again later";
        String shown = message == null || message.isBlank() ? "error " + code : (message.length() > 200 ? message.substring(0, 200) : message);
        return "Email was rejected: " + shown;
    }
}
