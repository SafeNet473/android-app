import org.safenet.relay.SetupLink;

/** Host test for the setup-link parser (javac + java, no Android). Links in the
 *  form the dashboard's GET /setup/phone-qr returns (CONTRACT-2026-12-05). */
public class SetupLinkTest {
    static int fails, checks;
    static void check(boolean c, String what) { checks++; System.out.println((c ? "ok   " : "FAIL ") + what); if (!c) fails++; }
    static boolean throwsOn(String link) {
        try { SetupLink.parse(link); return false; } catch (IllegalArgumentException e) { return true; }
    }

    public static void main(String[] a) {
        SetupLink l = SetupLink.parse("safenet://setup?u=http%3A%2F%2F192.168.1.20%3A8080%2Fphone%2Fab12cd"
                + "&c=FFFE&s=Sunrise%20House&w=64:Alice,91:Bob%20Smith");
        check(l.webhookUrl.equals("http://192.168.1.20:8080/phone/ab12cd"), "webhook URL decoded");
        check(l.company == 0xFFFE, "company FFFE");
        check(l.site.equals("Sunrise House"), "site decoded");
        check(l.wearers.size() == 2 && l.wearers.get(0).id == 64 && l.wearers.get(0).name.equals("Alice")
              && l.wearers.get(1).id == 91 && l.wearers.get(1).name.equals("Bob Smith"), "two wearers with names");
        check(SetupLink.hostOf(l.webhookUrl).equals("192.168.1.20:8080") && !l.encrypted(), "host and http");

        SetupLink p = SetupLink.parse("Scan me: safenet://setup?u=https%3A%2F%2Fsn.example.org%2Fphone%2Fx"
                + "&s=Caf%C3%A9+Rosa&w=70:Smith%2C%20J%3A%20Sr,71 trailing words");
        check(p.wearers.get(0).name.equals("Smith, J: Sr"), "encoded comma and colon in a name");
        check(p.wearers.get(1).name.isEmpty() && p.wearers.get(1).label().equals("Wearable 71"), "wearer without name");
        check(p.site.equals("Café Rosa"), "UTF-8 and '+' in the site");
        check(p.company == SetupLink.DEFAULT_COMPANY, "no c= gives FFFE");
        check(SetupLink.hostOf(p.webhookUrl).equals("sn.example.org") && p.encrypted(), "https host");

        check(SetupLink.parse("safenet://setup?u=http%3A%2F%2Fpi%2Fphone%2Ft").wearers.isEmpty(), "no w= watches all");

        // The hub's wearer list, next to the alert address (HubSync, 2026-12-09)
        check("https://sn.example.org/phone/abc/wearers".equals(SetupLink.wearersUrl("https://sn.example.org/phone/abc")), "wearers URL");
        check("http://192.168.1.20:8080/phone/ab12cd/wearers".equals(SetupLink.wearersUrl("http://192.168.1.20:8080/phone/ab12cd/")), "wearers URL: port, trailing slash");
        check("https://h/phone/t/wearers".equals(SetupLink.wearersUrl("https://h/phone/t?x=1")), "wearers URL: query dropped");
        check(SetupLink.wearersUrl("https://hooks.example.com/alert") == null, "not a hub: no wearers URL");
        check(SetupLink.wearersUrl("https://h/phone/") == null, "no token: no wearers URL");
        check(SetupLink.wearersUrl("") == null && SetupLink.wearersUrl(null) == null, "empty: no wearers URL");
        check(SetupLink.parse("SAFENET://SETUP?u=http%3A%2F%2Fpi%2Fp&c=0x1a2b").company == 0x1A2B, "case, 0x prefix");

        check(throwsOn("https://example.org"), "not a setup link");
        check(throwsOn("safenet://setup?c=FFFE&w=64:A"), "missing u=");
        check(throwsOn("safenet://setup?u=ftp%3A%2F%2Fpi%2Fx"), "u= not http(s)");
        check(throwsOn("safenet://setup?u=http%3A%2F%2Fpi%2Fx&c=XYZ"), "bad company");
        check(throwsOn("safenet://setup?u=http%3A%2F%2Fpi%2Fx&w=12:Anchor"), "wearer ID below 64");
        check(throwsOn("safenet://setup?u=http%3A%2F%2Fpi%2Fx&w=abc:Name"), "wearer ID not a number");

        String stored = SetupLink.encodeWearers(l.wearers);
        check(SetupLink.encodeWearers(SetupLink.parseWearers(stored)).equals(stored), "stored form round-trips");
        String lines = SetupLink.formatWearerLines(p.wearers);
        check(lines.equals("70: Smith, J: Sr\n71"), "lines form");
        check(SetupLink.parseWearerLines("64: Alice\n65 Bob\n66").size() == 3
              && SetupLink.parseWearerLines("64: Alice\n65 Bob\n66").get(1).name.equals("Bob"), "typed lines");
        System.out.println((fails == 0 ? "all passed" : "FAILED") + " (" + checks + " checks)");
        System.exit(fails == 0 ? 0 : 1);
    }
}
