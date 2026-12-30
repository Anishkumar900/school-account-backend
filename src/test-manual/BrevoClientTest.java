import com.school.service.BrevoClient;
import java.nio.charset.StandardCharsets;

/**
 * Checks BrevoClient against a mock server (see mock_brevo.py). Run:
 *   python3 src/test-manual/mock_brevo.py 18080 &      then
 *   java -cp <classes>:<jackson jars> BrevoClientTest http://localhost:18080/v3
 */
public class BrevoClientTest {
    static int failed = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "ok   " : "FAIL ") + what); if (!ok) failed++; }
    static BrevoClient.SendException fails(BrevoClient c, String to) {
        try { c.send("x", "a@b.co", to, null, null, "s", "<p>h</p>", null, null); return null; }
        catch (BrevoClient.SendException e) { return e; }
    }

    public static void main(String[] a) throws Exception {
        String url = a[0];
        BrevoClient good = new BrevoClient("xkeysib-good", url);

        String n = BrevoClient.cleanName("Green \"Valley\" <School>\r\nBcc: evil@x.com");
        check(!n.contains("\n") && !n.contains("\r") && !n.contains("<") && !n.contains("\""), "cleanName() strips quotes, brackets and line breaks: " + n);
        check("".equals(BrevoClient.cleanName(null)), "cleanName(null) is empty");

        // success with every field + a PDF attachment (mock answers 201 only if the whole payload is right)
        byte[] pdf = "%PDF-1.4 test é".getBytes(StandardCharsets.UTF_8);
        String id = good.send("Green School", "noreply@school.in", "parent@x.com", "admin@x.com", "school@x.com",
                "Fee receipt ₹500", "<p>Hello नमस्ते</p>", "receipt.pdf", pdf);
        check("<mock-id-1@brevo>".equals(id), "full email with cc, replyTo, unicode and attachment is accepted, id=" + id);

        BrevoClient.SendException e;
        e = fails(new BrevoClient("xkeysib-badkey", url), "p@x.com");
        check(e != null && e.status == 401 && e.getMessage().contains("BREVO_API_KEY") && !e.getMessage().contains("xkeysib-badkey"), "wrong key -> clear message, key not leaked: " + (e == null ? null : e.getMessage()));

        e = fails(new BrevoClient("xkeysib-ip", url), "p@x.com");
        check(e != null && e.status == 401 && e.getMessage().contains("Authorized IPs"), "unrecognised IP -> explains Authorized IPs");

        e = fails(new BrevoClient("xkeysib-account", url), "p@x.com");
        check(e != null && e.status == 403 && e.getMessage().contains("not be activated"), "account not activated -> message");

        e = fails(new BrevoClient("xkeysib-sender", url), "p@x.com");
        check(e != null && e.status == 400 && e.getMessage().contains("MAIL_FROM_EMAIL"), "unverified sender -> explains what to do");

        e = fails(new BrevoClient("xkeysib-quota", url), "p@x.com");
        check(e != null && e.status == 429 && e.getMessage().contains("limit of your Brevo plan"), "daily limit -> message, no retry");

        long t = System.currentTimeMillis();
        String id2 = new BrevoClient("xkeysib-ratelimit", url).send("x", "a@b.co", "p@x.com", null, null, "s", "<p>h</p>", null, null);
        long took = System.currentTimeMillis() - t;
        check("<mock-id-1@brevo>".equals(id2) && took >= 900, "429 with reset 1 s is retried and then succeeds (" + took + " ms)");

        e = fails(new BrevoClient("xkeysib-always429", url), "p@x.com");
        check(e != null && e.status == 429 && e.getMessage().contains("Too many emails"), "429 forever -> gives up after 3 tries");

        e = fails(new BrevoClient("xkeysib-server500", url), "p@x.com");
        check(e != null && e.status == 500 && e.getMessage().contains("having problems"), "500 -> friendly message");

        e = fails(new BrevoClient("xkeysib-invalid", url), "not-an-email");
        check(e != null && e.status == 400 && e.getMessage().startsWith("Email was rejected: "), "400 -> shows Brevo's reason: " + (e == null ? null : e.getMessage()));

        e = fails(new BrevoClient("", url), "p@x.com");
        check(e != null && e.getMessage().contains("BREVO_API_KEY"), "empty key -> tells you to set BREVO_API_KEY");

        try { good.send("x", "", "p@x.com", null, null, "s", "<p>h</p>", null, null); check(false, "empty sender must fail"); }
        catch (BrevoClient.SendException ex) { check(ex.getMessage().contains("MAIL_FROM_EMAIL"), "empty MAIL_FROM_EMAIL -> tells you to set it"); }

        e = fails(new BrevoClient("xkeysib-good", "http://localhost:1/v3"), "p@x.com");
        check(e != null && e.getMessage().contains("Could not reach"), "server down -> friendly message");

        System.out.println(failed == 0 ? "\nAll Brevo checks passed" : "\n" + failed + " CHECK(S) FAILED");
        System.exit(failed == 0 ? 0 : 1);
    }
}
