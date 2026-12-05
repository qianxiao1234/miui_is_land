package com.qianxiao1234.miuiisland.module;

import com.qianxiao1234.miuiisland.R;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** MIUI-styled settings page, injected via Settings home header. */
public final class IslandSettingsActivity extends Activity {

    private static final String PREFS = "aura_island_settings";
    private int accent;
    private int bg;
    private int card;
    private int textPrimary;
    private int textSecondary;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        resolveTheme();
        setTitle(R.string.island_settings_title);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(bg);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(32));
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);

        // Category label
        TextView category = new TextView(this);
        category.setText(R.string.island_settings_category);
        category.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        category.setTextColor(textSecondary);
        category.setPadding(dp(4), dp(8), dp(4), dp(10));
        root.addView(category);

        LinearLayout cardView = card();
        root.addView(cardView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 1. master switch
        addSwitchRow(cardView, R.string.island_enable_title, R.string.island_enable_summary,
                "aura_island_on", true);
        // 2. charging
        addSwitchRow(cardView, R.string.island_charge_title, R.string.island_charge_summary,
                "aura_island_charge", true);
        // 3. media
        addSwitchRow(cardView, R.string.island_media_title, R.string.island_media_summary,
                "aura_island_media", true);
        // 4. lyrics - WIP
        addInfoRow(cardView, R.string.island_lyrics_title, R.string.island_lyrics_summary, true);
        // 5. SMS code
        addInfoRow(cardView, R.string.island_sms_title, R.string.island_sms_summary, false);
        // 6. notifications - WIP
        addInfoRow(cardView, R.string.island_notify_title, R.string.island_notify_summary, true);
        // 7. pick apps - WIP
        addInfoRow(cardView, R.string.island_pick_apps_title, R.string.island_pick_apps_summary, true);
        // 8. calibration
        addClickRow(cardView, R.string.island_calib_title, R.string.island_calib_summary,
                v -> showCalibration());
    }

    private void resolveTheme() {
        // Follow MIUI theme via system attrs; fall back to light colors.
        bg = resolveColor(android.R.attr.colorBackground, 0xFFF5F5F7);
        card = resolveColor(android.R.attr.colorBackground, 0xFFFFFFFF);
        accent = resolveColor(android.R.attr.colorAccent, 0xFFFF6B00);
        textPrimary = resolveColor(android.R.attr.textColorPrimary, 0xFF1A1A1A);
        textSecondary = resolveColor(android.R.attr.textColorSecondary, 0xFF888888);
        // Soft card: blend toward white a bit for MIUI look on dark themes too.
        int r = Color.red(card), g = Color.green(card), b = Color.blue(card);
        card = Color.argb(0xFF,
                (int) (r * 0.92f + 255 * 0.08f),
                (int) (g * 0.92f + 255 * 0.08f),
                (int) (b * 0.92f + 255 * 0.08f));
    }

    private int resolveColor(int attr, int fallback) {
        TypedValue tv = new TypedValue();
        if (getTheme().resolveAttribute(attr, tv, true)) {
            // ColorStateList may be returned; try direct color first.
            if (tv.type >= TypedValue.TYPE_FIRST_COLOR_INT
                    && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                return tv.data;
            }
            try {
                return getResources().getColor(tv.resourceId, getTheme());
            } catch (Throwable ignored) {
            }
        }
        return fallback;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(card);
        gd.setCornerRadius(dp(16));
        c.setBackground(gd);
        c.setPadding(0, dp(4), 0, dp(4));
        return c;
    }

    private void addSwitchRow(LinearLayout parent, int titleRes, int summaryRes,
                              String key, boolean def) {
        LinearLayout row = row(titleRes, summaryRes, null, null);
        Switch sw = new Switch(this);
        sw.setChecked(Settings.Global.getInt(getContentResolver(), key, def ? 1 : 0) != 0);
        sw.setOnCheckedChangeListener((CompoundButton button, boolean on) -> {
            Settings.Global.putInt(getContentResolver(), key, on ? 1 : 0);
        });
        row.addView(sw, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        parent.addView(row);
        divider(parent);
    }

    private void addInfoRow(LinearLayout parent, int titleRes, int summaryRes, boolean wip) {
        LinearLayout row = row(titleRes, summaryRes, null,
                wip ? getString(R.string.island_wip) : null);
        row.setAlpha(wip ? 0.55f : 1f);
        parent.addView(row);
        divider(parent);
    }

    private void addClickRow(LinearLayout parent, int titleRes, int summaryRes,
                             View.OnClickListener click) {
        LinearLayout row = row(titleRes, summaryRes, "›", null);
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(click);
        parent.addView(row);
    }

    private LinearLayout row(int titleRes, int summaryRes, String arrow, String badge) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(72));
        row.setPadding(dp(18), dp(12), dp(16), dp(12));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText(titleRes);
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        title.setTextColor(textPrimary);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        textCol.addView(title);
        TextView summary = new TextView(this);
        summary.setText(summaryRes);
        summary.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        summary.setTextColor(textSecondary);
        textCol.addView(summary);
        if (badge != null) {
            TextView b = new TextView(this);
            b.setText(badge);
            b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
            b.setTextColor(accent);
            textCol.addView(b);
        }
        row.addView(textCol, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (arrow != null) {
            TextView a = new TextView(this);
            a.setText(arrow);
            a.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22);
            a.setTextColor(textSecondary);
            row.addView(a);
        }
        return row;
    }

    private void divider(LinearLayout parent) {
        View v = new View(this);
        v.setBackgroundColor(colorWithAlpha(textSecondary, 0x18));
        parent.addView(v, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1));
    }

    private int colorWithAlpha(int color, int alpha) {
        return (alpha << 24) | (color & 0x00FFFFFF);
    }

    /** Calibration sub-page: x/y/r written to system properties, read live by controller. */
    private void showCalibration() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bg);
        root.setPadding(dp(20), dp(20), dp(20), dp(20));

        TextView hint = new TextView(this);
        hint.setText(R.string.island_calib_hint);
        hint.setTextColor(textSecondary);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        root.addView(hint);

        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        final TextView x = numberField(root, R.string.island_calib_x,
                prefs.getInt("hole_x", 540));
        final TextView y = numberField(root, R.string.island_calib_y,
                prefs.getInt("hole_y", 52));
        final TextView r = numberField(root, R.string.island_calib_r,
                prefs.getInt("hole_r", 28));

        TextView apply = new TextView(this);
        apply.setText(R.string.island_calib_apply);
        apply.setTextColor(Color.WHITE);
        apply.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        apply.setGravity(Gravity.CENTER);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(accent);
        gd.setCornerRadius(dp(24));
        apply.setBackground(gd);
        apply.setPadding(dp(12), dp(12), dp(12), dp(12));
        apply.setOnClickListener(v -> {
            try {
                int xi = Integer.parseInt(x.getText().toString());
                int yi = Integer.parseInt(y.getText().toString());
                int ri = Integer.parseInt(r.getText().toString());
                prefs.edit().putInt("hole_x", xi).putInt("hole_y", yi)
                        .putInt("hole_r", ri).apply();
                // Persist to the same Global JSON the SystemUI module reads.
                try {
                    String json = Settings.Global.getString(getContentResolver(),
                            "aura_island_geometry");
                    org.json.JSONObject obj = json == null ? new org.json.JSONObject()
                            : new org.json.JSONObject(json);
                    obj.put("hole_x", xi).put("hole_y", yi).put("hole_r", ri);
                    Settings.Global.putString(getContentResolver(),
                            "aura_island_geometry", obj.toString());
                } catch (Throwable ignored) {
                }
                // Mirror to debug props so the ring (if enabled) follows immediately.
                SystemProp.set("debug.aura.island.ring.x", String.valueOf(xi));
                SystemProp.set("debug.aura.island.ring.y", String.valueOf(yi));
                SystemProp.set("debug.aura.island.ring.r", String.valueOf(ri));
                Toast.makeText(this, R.string.island_calib_applied, Toast.LENGTH_SHORT).show();
            } catch (NumberFormatException e) {
                Toast.makeText(this, "Invalid number", Toast.LENGTH_SHORT).show();
            }
        });
        root.addView(apply, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);
    }

    private TextView numberField(LinearLayout root, int labelRes, int value) {
        TextView label = new TextView(this);
        label.setText(labelRes);
        label.setTextColor(textSecondary);
        label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        label.setPadding(dp(4), dp(14), dp(4), dp(4));
        root.addView(label);
        TextView input = new TextView(this);
        input.setText(String.valueOf(value));
        input.setTextColor(textPrimary);
        input.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        input.setBackgroundColor(colorWithAlpha(textSecondary, 0x10));
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        root.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return input;
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    /** Reflective SystemProperties.set (hidden API on Android 13). */
    private static final class SystemProp {
        static void set(String key, String value) {
            try {
                Class<?> c = Class.forName("android.os.SystemProperties");
                java.lang.reflect.Method m = c.getDeclaredMethod("set", String.class, String.class);
                m.setAccessible(true);
                m.invoke(null, key, value);
            } catch (Throwable ignored) {
            }
        }
    }
}
