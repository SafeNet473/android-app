package org.safenet.relay;

/**
 * The wearable's Bluetooth advertisement, as safenet_proto.h defines it.
 *
 * Manufacturer-specific data: company ID (the customer's, set at setup;
 * 0xFFFF when not provisioned), then little endian:
 *   wearable_id u8 | conn_cnt u16 | event_seq u16 | event_kind u8
 * Android's ScanRecord.getManufacturerSpecificData(company) returns the 6
 * bytes after the company ID. event_kind: low nibble = kind of the latest
 * event, top bits = SN_WEAR_F_* status. A change of event_seq is a new event.
 *
 * Battery: a separate Service Data AD with UUID 0x180F: pct, state, vbat20.
 */
public final class SnAdvert {
    public static final int DEFAULT_COMPANY = 0xFFFF;
    public static final int WEAR_MIN = 64;
    public static final int WEAR_MAX = 254;

    public static final int KIND_NONE = 0;
    public static final int KIND_FALL = 1;
    public static final int KIND_SOS = 2;
    public static final int KIND_CANCEL = 3;

    static final int KIND_MASK = 0x0F;
    static final int F_TOUCH = 0x40; // has a touch sensor: F_WORN is valid
    static final int F_WORN = 0x80;

    /** How long the wearer can cancel (SN_GRACE_FALL_MS / SN_GRACE_SOS_MS). */
    public static final long GRACE_FALL_MS = 20000;
    public static final long GRACE_SOS_MS = 5000;

    public static final int BATT_UNKNOWN = 0xFF;
    /** sn_batt_t.state (safenet_proto.h enum sn_batt_state). */
    public static final int BST_UNKNOWN = 0, BST_DISCHARGING = 1, BST_CHARGING = 2, BST_FULL = 3, BST_FAULT = 4;

    public final int wearableId;
    public final int connCount;
    public final int eventSeq;
    public final int eventKind;
    /** null when the wearable has no touch sensor. */
    public final Boolean worn;

    private SnAdvert(int wearableId, int connCount, int eventSeq, int eventKind, Boolean worn) {
        this.wearableId = wearableId;
        this.connCount = connCount;
        this.eventSeq = eventSeq;
        this.eventKind = eventKind;
        this.worn = worn;
    }

    /** Returns null for anything that is not a SafeNet wearable advert. */
    public static SnAdvert parse(byte[] d) {
        if (d == null || d.length != 6) {
            return null;
        }
        int id = d[0] & 0xff;
        if (id < WEAR_MIN || id > WEAR_MAX) {
            return null;
        }
        int conn = (d[1] & 0xff) | (d[2] & 0xff) << 8;
        int seq = (d[3] & 0xff) | (d[4] & 0xff) << 8;
        int k = d[5] & 0xff;
        Boolean worn = (k & F_TOUCH) != 0 ? Boolean.valueOf((k & F_WORN) != 0) : null;
        return new SnAdvert(id, conn, seq, k & KIND_MASK, worn);
    }

    /** Battery percent from the 0x180F service data, or BATT_UNKNOWN. */
    public static int batteryPct(byte[] svc) {
        if (svc == null || svc.length < 1) return BATT_UNKNOWN;
        int pct = svc[0] & 0xff;
        return pct <= 100 ? pct : BATT_UNKNOWN;
    }

    /** Battery voltage in mV from the 0x180F service data, 0 = unknown. */
    public static int batteryMv(byte[] svc) {
        return svc == null || svc.length < 3 ? 0 : (svc[2] & 0xff) * 20;
    }

    /** Charger state from the 0x180F service data (BST_*), BST_UNKNOWN if absent. */
    public static int batteryState(byte[] svc) {
        if (svc == null || svc.length < 2) return BST_UNKNOWN;
        int st = svc[1] & 0xff;
        return st <= BST_FAULT ? st : BST_UNKNOWN;
    }

    /** "on battery", "charging", "charged (on USB)", "CHARGER FAULT", or "" if not sent. */
    public static String batteryStateWords(int state) {
        switch (state) {
            case BST_DISCHARGING: return "on battery";
            case BST_CHARGING: return "charging";
            case BST_FULL: return "charged (on USB)";
            case BST_FAULT: return "CHARGER FAULT";
            default: return "";
        }
    }

    public static long graceMs(int kind) {
        return kind == KIND_FALL ? GRACE_FALL_MS : kind == KIND_SOS ? GRACE_SOS_MS : 0;
    }

    /** A made-up advert for the "send test alert" button. */
    public static SnAdvert forTest(int wearableId) {
        return new SnAdvert(wearableId, 0, 0, KIND_SOS, null);
    }

    public static String kindName(int kind) {
        switch (kind) {
            case KIND_FALL: return "FALL";
            case KIND_SOS: return "SOS";
            case KIND_CANCEL: return "CANCEL";
            case KIND_NONE: return "none";
            default: return "event " + kind;
        }
    }

    public static String hex(byte[] d) {
        if (d == null) return "";
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }
}
