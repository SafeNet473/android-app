package org.safenet.relay;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Small builders for the code-built screens (the app has no XML layouts).
 * Colours sit on top of the platform Material theme set in the manifest.
 */
final class Ui {
    static final int BLUE = 0xFF1565C0;
    static final int RED = 0xFFC62828;
    static final int RED_BG = 0xFFFFEBEE;
    static final int GREEN = 0xFF2E7D32;
    static final int GREEN_BG = 0xFFE8F5E9;
    static final int AMBER_BG = 0xFFFFF8E1;
    static final int CARD_BG = 0xFFF3F4F6;
    static final int DIM = 0xFF5F6368;
    static final int TEXT = 0xFF202124;

    private final Activity a;
    private final float density;

    Ui(Activity a) {
        this.a = a;
        this.density = a.getResources().getDisplayMetrics().density;
    }

    int dp(int v) {
        return Math.round(v * density);
    }

    /* ---- layout ---- */

    LinearLayout column() {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        return c;
    }

    /** A scrolling page with padding; add views to the returned column. */
    LinearLayout scrollPage() {
        LinearLayout c = column();
        c.setPadding(dp(20), dp(20), dp(20), dp(20));
        ScrollView sv = new ScrollView(a);
        sv.addView(c);
        a.setContentView(sv);
        return c;
    }

    /**
     * A wizard screen: step label, title and text that scroll, with the
     * buttons pinned at the bottom where a thumb finds them.
     */
    static final class Page {
        final LinearLayout content, actions;

        Page(LinearLayout content, LinearLayout actions) {
            this.content = content;
            this.actions = actions;
        }
    }

    Page wizardPage(String step, String title, String body) {
        LinearLayout root = column();
        ScrollView sv = new ScrollView(a);
        LinearLayout content = column();
        content.setPadding(dp(24), dp(24), dp(24), dp(8));
        sv.addView(content);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        LinearLayout actions = column();
        actions.setPadding(dp(24), dp(8), dp(24), dp(24));
        root.addView(actions);
        a.setContentView(root);

        if (step != null) content.addView(label(step));
        content.addView(title(title));
        if (body != null) content.addView(body(body));
        return new Page(content, actions);
    }

    /** A rounded box with a background colour. */
    LinearLayout card(int bg) {
        LinearLayout c = column();
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(dp(12));
        c.setBackground(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        c.setLayoutParams(lp);
        return c;
    }

    View space(int dpHeight) {
        View v = new View(a);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(dpHeight)));
        return v;
    }

    /* ---- text ---- */

    TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    TextView title(String s) {
        TextView t = text(s, 26, TEXT, true);
        t.setPadding(0, dp(4), 0, dp(12));
        return t;
    }

    TextView heading(String s) {
        TextView t = text(s, 20, TEXT, true);
        t.setPadding(0, dp(16), 0, dp(4));
        return t;
    }

    TextView body(String s) {
        TextView t = text(s, 18, TEXT, false);
        t.setLineSpacing(0, 1.15f);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    TextView label(String s) {
        return text(s, 14, DIM, false);
    }

    /** "Label   value" on one line, for wearer cards and the confirm screen. */
    LinearLayout row(String label, String value) {
        LinearLayout r = new LinearLayout(a);
        r.setPadding(0, dp(3), 0, dp(3));
        TextView l = text(label, 16, DIM, false);
        r.addView(l, new LinearLayout.LayoutParams(dp(110), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView v = text(value, 16, TEXT, false);
        r.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return r;
    }

    /* ---- buttons and fields ---- */

    /** The main action of a screen: full width, tall, coloured. */
    Button bigButton(String s, Runnable onClick) {
        return button(s, onClick, BLUE, 0xFFFFFFFF);
    }

    Button bigButton(String s, int color, Runnable onClick) {
        return button(s, onClick, color, 0xFFFFFFFF);
    }

    /** A second choice under the main button: same size, quieter. */
    Button plainButton(String s, Runnable onClick) {
        return button(s, onClick, 0xFFE8EAED, TEXT);
    }

    private Button button(String s, final Runnable onClick, int bg, int fg) {
        Button b = new Button(a);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(18);
        b.setTextColor(fg);
        b.setMinHeight(dp(60));
        b.setGravity(Gravity.CENTER);
        b.setBackgroundTintList(ColorStateList.valueOf(bg));
        b.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        b.setLayoutParams(lp);
        return b;
    }

    /** A labelled text field added to col. */
    EditText field(LinearLayout col, String label, String value, int inputType) {
        TextView l = label(label);
        l.setPadding(0, dp(14), 0, 0);
        col.addView(l);
        EditText e = new EditText(a);
        e.setInputType(inputType);
        e.setText(value);
        e.setTextSize(17);
        if ((inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0) {
            e.setMinLines(2);
            e.setGravity(Gravity.TOP | Gravity.START);
        }
        col.addView(e);
        return e;
    }
}
