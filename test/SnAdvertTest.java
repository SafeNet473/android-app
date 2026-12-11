import org.safenet.relay.SnAdvert;

/** Host test for the advert parser (javac + java, no Android). Bytes as safenet_proto.h's
 *  sn_adv_t after the company ID: wearable_id, conn_cnt, event_seq, event_kind. */
public class SnAdvertTest {
    static int fails, checks;
    static void check(boolean c, String what) { checks++; System.out.println((c ? "ok   " : "FAIL ") + what); if (!c) fails++; }
    static byte[] b(int... v) { byte[] r = new byte[v.length]; for (int i = 0; i < v.length; i++) r[i] = (byte) v[i]; return r; }

    public static void main(String[] a) {
        SnAdvert x = SnAdvert.parse(b(64, 0x02, 0x01, 0x04, 0x03, 1));
        check(x != null && x.wearableId == 64 && x.connCount == 0x0102 && x.eventSeq == 0x0304
              && x.eventKind == SnAdvert.KIND_FALL && x.worn == null, "FALL, no touch sensor");
        SnAdvert y = SnAdvert.parse(b(91, 0, 0, 0xff, 0xff, 0x80 | 0x40 | 2));
        check(y != null && y.eventKind == SnAdvert.KIND_SOS && y.eventSeq == 65535
              && Boolean.TRUE.equals(y.worn), "SOS while worn (flags in the top bits)");
        SnAdvert z = SnAdvert.parse(b(92, 0, 0, 5, 0, 0x40 | 3));
        check(z != null && z.eventKind == SnAdvert.KIND_CANCEL && Boolean.FALSE.equals(z.worn),
              "CANCEL, not worn");
        check(SnAdvert.parse(b(63, 0, 0, 0, 0, 0)) == null, "id 63 is an anchor");
        check(SnAdvert.parse(b(255, 0, 0, 0, 0, 0)) == null, "id 255 rejected");
        check(SnAdvert.parse(b(64, 0, 0, 0, 0)) == null, "too short");
        check(SnAdvert.parse(b(64, 0, 0, 0, 0, 0, 0, 0)) == null, "too long");
        check(SnAdvert.parse(null) == null, "null");
        check(SnAdvert.batteryPct(b(87, 1, 200)) == 87 && SnAdvert.batteryMv(b(87, 1, 200)) == 4000,
              "battery 87 %, 4.00 V");
        check(SnAdvert.batteryPct(b(0xff, 0, 0)) == SnAdvert.BATT_UNKNOWN
              && SnAdvert.batteryPct(null) == SnAdvert.BATT_UNKNOWN, "battery unknown");
        check(SnAdvert.batteryState(b(100, 1, 209)) == SnAdvert.BST_DISCHARGING
              && SnAdvert.batteryStateWords(SnAdvert.BST_DISCHARGING).equals("on battery"),
              "battery state: on battery");
        check(SnAdvert.batteryState(b(99, 2, 211)) == SnAdvert.BST_CHARGING
              && SnAdvert.batteryState(b(50, 9, 0)) == SnAdvert.BST_UNKNOWN
              && SnAdvert.batteryState(b(50)) == SnAdvert.BST_UNKNOWN, "battery state");
        check(SnAdvert.batteryStateWords(SnAdvert.BST_UNKNOWN).isEmpty(), "no state words for old wearables");
        check(SnAdvert.graceMs(SnAdvert.KIND_FALL) == 20000 && SnAdvert.graceMs(SnAdvert.KIND_SOS) == 5000,
              "grace periods match safenet_proto.h");
        check(SnAdvert.kindName(3).equals("CANCEL"), "kind names");
        System.out.println((fails == 0 ? "all passed" : "FAILED") + " (" + checks + " checks)");
        System.exit(fails == 0 ? 0 : 1);
    }
}
