package org.safenet.relay;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The setup link the dashboard shows as a QR code (plain Java, no Android,
 * so test/SetupLinkTest.java can run it on the host):
 *
 *   safenet://setup?u=<webhook URL>&c=FFFE&s=<site>&w=<wid>:<name>,...[&n=<ntfy topic>[&ns=<ntfy server>]]
 *
 * n, ns (optional): the Pi's NTFY_TOPIC, and NTFY_SERVER when it is not ntfy.sh
 * (safenet-rpi phone_setup_uri). The app pushes there itself when it can't reach
 * the dashboard. A full URL in n is taken as is. A bad n/ns is ignored (no push),
 * never a reason to refuse the setup.
 * u, s, n, ns and each name are URL-encoded. Each wearer item is split on ',' and
 * ':' before decoding, so a name may hold an encoded comma or colon.
 */
public final class SetupLink {
    public static final String PREFIX = "safenet://setup";
    /** Company ID when the link has none: the team's bench builds. */
    public static final int DEFAULT_COMPANY = 0xFFFE;

    /** One wearable to watch. name is "" when the dashboard has none. */
    public static final class Wearer {
        public final int id;
        public final String name;

        public Wearer(int id, String name) {
            this.id = id;
            this.name = name == null ? "" : name.trim();
        }

        /** "Alice", or "Wearable 64" when there is no name. */
        public String label() {
            return name.isEmpty() ? "Wearable " + id : name;
        }
    }

    public final String webhookUrl;
    /** Full ntfy URL (server/topic), or "" if the link has none. */
    public final String ntfyUrl;
    public final int company;
    public final String site;
    public final List<Wearer> wearers;

    private SetupLink(String webhookUrl, String ntfyUrl, int company, String site, List<Wearer> wearers) {
        this.webhookUrl = webhookUrl;
        this.ntfyUrl = ntfyUrl;
        this.company = company;
        this.site = site;
        this.wearers = Collections.unmodifiableList(wearers);
    }

    /**
     * Parses a setup link. Text around it is ignored, so a pasted message
     * such as "Open safenet://setup?..." works.
     * @throws IllegalArgumentException with a message fit to show the user.
     */
    public static SetupLink parse(String text) {
        if (text == null) throw new IllegalArgumentException("No link given.");
        int at = text.toLowerCase(Locale.US).indexOf(PREFIX);
        if (at < 0) {
            throw new IllegalArgumentException("This is not a SafeNet setup link. It should start with "
                    + PREFIX + "?");
        }
        String link = text.substring(at).split("\\s", 2)[0];
        int q = link.indexOf('?');
        if (q < 0) throw new IllegalArgumentException("The setup link has no settings in it.");

        String url = null, site = "", comp = null, w = "", ntfy = "", ntfyServer = "";
        for (String kv : link.substring(q + 1).split("&")) {
            int eq = kv.indexOf('=');
            String k = eq < 0 ? kv : kv.substring(0, eq);
            String v = eq < 0 ? "" : kv.substring(eq + 1);
            if (k.equals("u")) url = decode(v).trim();
            else if (k.equals("s")) site = decode(v).trim();
            else if (k.equals("c")) comp = decode(v).trim();
            else if (k.equals("n")) ntfy = decode(v).trim();
            else if (k.equals("ns")) ntfyServer = decode(v).trim();
            else if (k.equals("w")) w = v; // decoded per item below
        }

        if (url == null || url.isEmpty()) {
            throw new IllegalArgumentException("The setup link has no web address (u=) for alerts.");
        }
        if (hostOf(url) == null) {
            throw new IllegalArgumentException("The alert web address is not valid: " + url);
        }
        int company = DEFAULT_COMPANY;
        if (comp != null && !comp.isEmpty()) {
            company = parseCompany(comp);
            if (company < 0) throw new IllegalArgumentException("The company ID is not valid: " + comp);
        }
        return new SetupLink(url, ntfyUrlOf(ntfy, ntfyServer), company, site, parseWearers(w));
    }

    /** Company ID from hex text ("FFFE", "0xfffe"), or -1. */
    public static int parseCompany(String hex) {
        try {
            int c = Integer.parseInt(hex.trim().replaceFirst("(?i)^0x", ""), 16);
            return c >= 1 && c <= 0xFFFF ? c : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * The ntfy URL for a setting: a full http(s) URL as is, a bare topic on
     * ntfy.sh, "" for none.
     */
    public static String ntfyUrlOf(String setting) {
        return ntfyUrlOf(setting, "");
    }

    /**
     * The ntfy URL from a topic (or full URL) and a server ("" = ntfy.sh). "" when
     * there is no topic, or the topic or server is not usable.
     */
    public static String ntfyUrlOf(String topic, String server) {
        String t = topic == null ? "" : topic.trim();
        if (t.isEmpty()) return "";
        if (hostOf(t) != null) return t;
        if (!t.matches("[A-Za-z0-9_-]{1,64}")) return "";
        String srv = server == null ? "" : server.trim();
        while (srv.endsWith("/")) srv = srv.substring(0, srv.length() - 1);
        if (srv.isEmpty()) srv = "https://ntfy.sh";
        else if (hostOf(srv) == null) return "";
        return srv + "/" + t;
    }

    /** "host" or "host:port" of an http(s) URL, or null if it is not one. */
    public static String hostOf(String url) {
        try {
            URI u = new URI(url);
            String s = u.getScheme();
            if (s == null || !(s.equalsIgnoreCase("http") || s.equalsIgnoreCase("https"))) return null;
            if (u.getHost() == null) return null;
            return u.getPort() < 0 ? u.getHost() : u.getHost() + ":" + u.getPort();
        } catch (URISyntaxException e) {
            return null;
        }
    }

    /**
     * Where the hub serves its current wearer list, from the alert web
     * address: ".../phone/<token>" gives ".../phone/<token>/wearers". null
     * when the address is not a SafeNet hub's (another webhook): then the
     * list only changes by a new QR code or by hand.
     */
    public static String wearersUrl(String webhook) {
        if (webhook == null || hostOf(webhook.trim()) == null) return null;
        try {
            URI u = new URI(webhook.trim());
            String path = u.getRawPath() == null ? "" : u.getRawPath();
            while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
            int at = path.indexOf("/phone/");
            if (at < 0 || path.length() <= at + "/phone/".length()) return null;
            return u.getScheme() + "://" + u.getRawAuthority() + path + "/wearers";
        } catch (URISyntaxException e) {
            return null;
        }
    }

    public boolean encrypted() {
        return webhookUrl.toLowerCase(Locale.US).startsWith("https:");
    }

    /**
     * Wearers in the link's "w" form: "64:Alice,65:Bob%20Smith". Names are
     * URL-decoded; a bare "64" has no name. Later duplicates win.
     */
    public static List<Wearer> parseWearers(String w) {
        Map<Integer, Wearer> out = new LinkedHashMap<>();
        if (w == null) return new ArrayList<>();
        for (String item : w.split(",")) {
            item = item.trim();
            if (item.isEmpty()) continue;
            int colon = item.indexOf(':');
            String idText = decode(colon < 0 ? item : item.substring(0, colon)).trim();
            String name = colon < 0 ? "" : decode(item.substring(colon + 1));
            Wearer x = new Wearer(parseId(idText), name);
            out.put(x.id, x);
        }
        return new ArrayList<>(out.values());
    }

    /** The "w" form of a list, for storing it (see parseWearers). */
    public static String encodeWearers(List<Wearer> ws) {
        StringBuilder sb = new StringBuilder();
        for (Wearer x : ws) {
            if (sb.length() > 0) sb.append(',');
            sb.append(x.id);
            if (!x.name.isEmpty()) sb.append(':').append(encode(x.name));
        }
        return sb.toString();
    }

    /**
     * Wearers typed by hand, one per line: "64: Alice" or "64 Alice" or "64".
     * Commas also separate entries, so a typed name cannot hold one.
     */
    public static List<Wearer> parseWearerLines(String text) {
        Map<Integer, Wearer> out = new LinkedHashMap<>();
        for (String line : text.split("[,\\n]")) {
            line = line.trim();
            if (line.isEmpty()) continue;
            String[] parts = line.split("[:\\s]+", 2);
            Wearer x = new Wearer(parseId(parts[0]), parts.length > 1 ? parts[1] : "");
            out.put(x.id, x);
        }
        return new ArrayList<>(out.values());
    }

    /** One wearer per line, the form parseWearerLines reads back. */
    public static String formatWearerLines(List<Wearer> ws) {
        StringBuilder sb = new StringBuilder();
        for (Wearer x : ws) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(x.id);
            if (!x.name.isEmpty()) sb.append(": ").append(x.name);
        }
        return sb.toString();
    }

    private static int parseId(String s) {
        int id;
        try {
            id = Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("\"" + s + "\" is not a wearable ID.");
        }
        if (id < SnAdvert.WEAR_MIN || id > SnAdvert.WEAR_MAX) {
            throw new IllegalArgumentException("Wearable ID " + id + " is out of range ("
                    + SnAdvert.WEAR_MIN + "-" + SnAdvert.WEAR_MAX + ").");
        }
        return id;
    }

    static String decode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new AssertionError(e);
        } catch (IllegalArgumentException e) {
            return s; // a stray '%': keep the text as it is
        }
    }

    static String encode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }
}
