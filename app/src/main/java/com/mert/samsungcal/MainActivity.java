package com.mert.samsungcal;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    // ---- setting definitions ------------------------------------------------------------

    static final String WB2 = "WB2PointControl";
    static final String[] WB2_KEYS = {"R-Gain", "G-Gain", "B-Gain", "R-Offset", "G-Offset", "B-Offset"};
    static final String[] INTERVALS = new String[20];
    static {
        for (int i = 0; i < 20; i++) INTERVALS[i] = ((i + 1) * 5) + "%";
    }
    static final String[] CMS_COLORS = {"Red", "Green", "Blue", "Yellow", "Cyan", "Magenta"};

    /** One TV control. options == null means numeric. */
    static class Setting {
        final String key, label, method, param;
        String[] options;            // not final: gamma mode options depend on the content (SDR/HDR10/HLG)
        View row;
        Object value;                // last value read from the TV
        TextView valueView;          // numeric rows
        Spinner spinner;             // enum rows
        boolean available = true;

        Setting(String key, String label, String method, String param, String[] options) {
            this.key = key; this.label = label; this.method = method; this.param = param; this.options = options;
        }
    }

    final Map<String, Setting> settings = new LinkedHashMap<>();
    final List<String[]> sections = new ArrayList<>();   // {title, key1, key2, ...}

    void def(String key, String label, String method, String param, String... options) {
        settings.put(key, new Setting(key, label, method, param, options.length == 0 ? null : options));
    }

    void defineSettings() {
        def("backlight", "Backlight (Brightness)", "backlightControl", "backlight");
        def("contrast", "Contrast", "contrastControl", "contrast");
        def("brightness", "Brightness (Shadow Detail)", "brightnessControl", "brightness");
        def("color", "Colour", "colorControl", "color");
        def("tint", "Tint (G/R)", "tintControl", "tint");
        def("sharpness", "Sharpness", "sharpnessControl", "sharpness");
        def("colortone", "Colour Tone", "colorToneControl", "colorTone", "Cool", "Standard", "Warm1", "Warm2");
        def("localdimming", "Local Dimming", "localDimmingControl", "localDimming", "Off", "Low", "Standard", "High");
        def("contrastenh", "Contrast Enhancer", "contrastEnhancerControl", "contrastEnhancer", "Off", "Low", "High");
        sections.add(new String[]{"Picture", "backlight", "contrast", "brightness", "color", "tint", "sharpness",
                "colortone", "localdimming", "contrastenh"});

        def("gammamode", "Gamma", "gammaModeControl", "gammaMode", "2.2", "BT.1886");
        def("gamma1886", "BT.1886 adjust", "gamma.BT1886Control", "gamma.BT1886");
        def("gamma2084", "ST.2084 adjust", "gamma.ST2084Control", "gamma.ST2084");
        def("gammahlg", "HLG adjust", "gamma.HLGControl", "gamma.HLG");
        sections.add(new String[]{"Gamma", "gammamode", "gamma1886", "gamma2084", "gammahlg"});

        for (String k : WB2_KEYS) def("wb2." + k, k, WB2, k);
        String[] wb2s = new String[7];
        wb2s[0] = "White Balance – 2 point";
        for (int i = 0; i < 6; i++) wb2s[i + 1] = "wb2." + WB2_KEYS[i];
        sections.add(wb2s);

        def("wb20mode", "20 point mode", "WB20PointModeControl", "WB20PointMode", "Off", "On");
        def("wb20interval", "Interval", "WB20P.IntervalControl", "WB20P.Interval", INTERVALS);
        def("wb20red", "Red", "WB20P.RedControl", "WB20P.Red");
        def("wb20green", "Green", "WB20P.GreenControl", "WB20P.Green");
        def("wb20blue", "Blue", "WB20P.BlueControl", "WB20P.Blue");

        def("colorspace", "Colour Space", "colorSpaceControl", "colorSpace", "Auto", "Native", "Custom");
        def("cmscolor", "Colour", "colorSpace.ColorControl", "colorSpace.Color", CMS_COLORS);
        def("cmsred", "Red", "colorSpace.RedControl", "colorSpace.Red");
        def("cmsgreen", "Green", "colorSpace.GreenControl", "colorSpace.Green");
        def("cmsblue", "Blue", "colorSpace.BlueControl", "colorSpace.Blue");

        def("rgbonly", "RGB Only Mode", "RGBOnlyModeControl", "RGBOnlyMode", "Off", "Red", "Green", "Blue");
        sections.add(new String[]{"Tools", "rgbonly"});
    }

    /** Changing these alters what the other controls mean, so re-read everything afterwards. */
    static final List<String> REREAD_ALL = Arrays.asList("gammamode", "wb20mode", "colorspace");

    // ---- state / plumbing ---------------------------------------------------------------

    ExecutorService exec = Executors.newSingleThreadExecutor();   // TV dislikes parallel connections
    TvClient tv;
    SharedPreferences prefs;
    TextView status, pictureModeView;
    EditText hostEdit, portEdit;
    boolean updatingUi = false;

    static final int BG = Color.rgb(12, 12, 12), FG = Color.rgb(200, 200, 200), DIM = Color.rgb(120, 120, 120),
            ACCENT = Color.rgb(0, 99, 163), ERR = Color.rgb(220, 80, 80);

    void bg(Runnable r) { exec.execute(r); }
    void ui(Runnable r) { runOnUiThread(r); }

    void setStatus(String s, boolean error) {
        ui(() -> { status.setText(s); status.setTextColor(error ? ERR : FG); });
    }

    // ---- tap coalescing -------------------------------------------------------------------
    // The first tap is sent at once. Taps that arrive while it is in flight only move the target;
    // when the write finishes the app waits 150 ms for more taps, then sends the final value once.

    static final int PENDING = Color.rgb(255, 205, 0);
    static final int SETTLE_MS = 150;
    final Handler main = new Handler(Looper.getMainLooper());
    final Map<String, Slot> slots = new java.util.concurrent.ConcurrentHashMap<>();

    interface Display { void show(Integer value, boolean pending); }
    interface Sender { Result send(int value) throws Exception; }   // runs on the worker thread

    static class Result {
        Integer value;   // what the TV now reports
        String error;    // null when accepted
        long ms;
    }

    static class Slot {
        volatile Integer desired;   // latest value the user asked for, null when settled
        Integer sent;
        boolean inFlight, scheduled;
        int writes;
        Display display;
        Sender sender;
        String name;
    }

    /** Current target for a control: the pending value if a burst is under way, else the TV's value. */
    Integer target(String id, Integer confirmed) {
        Slot sl = slots.get(id);
        return sl != null && sl.desired != null ? sl.desired : confirmed;
    }

    void request(String id, String name, int value, Display d, Sender sender) {
        Slot sl = slots.get(id);
        if (sl == null) { sl = new Slot(); slots.put(id, sl); }
        sl.desired = value;
        sl.display = d;
        sl.sender = sender;
        sl.name = name;
        d.show(value, true);
        if (!sl.inFlight && !sl.scheduled) dispatch(sl);
    }

    void dispatch(Slot sl) {
        final int v = sl.desired;
        sl.inFlight = true;
        sl.sent = v;
        sl.writes++;
        final Sender sender = sl.sender;
        bg(() -> {
            Result r;
            long t0 = System.currentTimeMillis();
            try {
                r = sender.send(v);
            } catch (Exception e) {
                r = new Result();
                r.error = e.getMessage();
            }
            r.ms = System.currentTimeMillis() - t0;
            final Result fr = r;
            ui(() -> completed(sl, fr));
        });
    }

    void completed(Slot sl, Result r) {
        sl.inFlight = false;
        if (sl.desired != null && !sl.desired.equals(sl.sent)) {
            // More taps arrived meanwhile: let the burst settle, then send the final value once.
            sl.scheduled = true;
            main.postDelayed(() -> { sl.scheduled = false; if (!sl.inFlight && sl.desired != null) dispatch(sl); }, SETTLE_MS);
            return;
        }
        int writes = sl.writes;
        sl.writes = 0;
        sl.desired = null;
        sl.display.show(r.value, false);
        String taps = writes > 1 ? " (" + writes + " writes)" : "";
        if (r.error != null) setStatus(sl.name + " → " + sl.sent + " ✗ " + r.error, true);
        else setStatus(sl.name + " → " + r.value + " ✓ " + r.ms + " ms" + taps, false);
    }

    /** Reads the echoed value from a write response, or null when the TV did not echo it. */
    static Integer echoed(JSONObject resp, String param) {
        JSONObject res = resp.optJSONObject("result");
        Object v = res == null ? null : res.opt(param);
        return v instanceof Number ? ((Number) v).intValue() : null;
    }

    int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    // ---- UI -----------------------------------------------------------------------------

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("cal", MODE_PRIVATE);
        defineSettings();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(12), dp(28), dp(12), dp(12));

        // connection row
        LinearLayout conn = row();
        hostEdit = edit(prefs.getString("host", "192.168.0.111"), InputType.TYPE_CLASS_TEXT);
        portEdit = edit(String.valueOf(prefs.getInt("port", 1516)), InputType.TYPE_CLASS_NUMBER);
        conn.addView(hostEdit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 3));
        conn.addView(portEdit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));
        conn.addView(button("Pair", v -> pair()));
        conn.addView(button("Read", v -> {
            if (currentTab == 1) loadGrid(wb20Grid);
            else if (currentTab == 2) loadGrid(cmsGrid);
            else readAll();
        }));
        root.addView(conn);

        LinearLayout tools = row();
        tools.addView(button("Backup", v -> backup()), weight());
        tools.addView(button("Backups", v -> chooseRestore()), weight());
        tools.addView(button("Disconnect", v -> confirmDisconnect()), weight());
        root.addView(tools);

        pictureModeView = text("Picture mode: –", 14, FG);
        root.addView(pictureModeView);
        status = text("Not connected", 13, DIM);
        status.setPadding(0, dp(4), 0, dp(6));
        root.addView(status);

        // tabs
        LinearLayout tabs = row();
        tabButtons = new Button[3];
        String[] tabNames = {"Main", "20-point", "CMS"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            tabButtons[i] = button(tabNames[i], v -> showTab(idx));
            tabs.addView(tabButtons[i], weight());
        }
        root.addView(tabs);

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        for (String[] sec : sections) {
            TextView h = text(sec[0], 15, ACCENT);
            h.setTypeface(Typeface.DEFAULT_BOLD);
            h.setPadding(0, dp(14), 0, dp(4));
            list.addView(h);
            for (int i = 1; i < sec.length; i++) list.addView(settingRow(settings.get(sec[i])));
            if (sec[0].startsWith("White Balance – 2")) list.addView(button("Reset 2-point to 0", v -> confirmResetWb2()));
        }

        wb20Grid = new Grid("White Balance – 20 point", "wb20mode", "wb20interval", INTERVALS,
                new String[]{"wb20red", "wb20green", "wb20blue"});
        cmsGrid = new Grid("Colour Space (CMS) – set Colour Space to Custom", "colorspace", "cmscolor", CMS_COLORS,
                new String[]{"cmsred", "cmsgreen", "cmsblue"});

        pages = new ScrollView[3];
        View[] contents = {list, buildGridPage(wb20Grid), buildGridPage(cmsGrid)};
        LinearLayout pageHost = new LinearLayout(this);
        pageHost.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < 3; i++) {
            pages[i] = new ScrollView(this);
            pages[i].addView(contents[i]);
            pageHost.addView(pages[i], new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
        }
        root.addView(pageHost, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        showTab(0);
        updateGammaUi();   // hide gamma sliders until the TV says which gamma is active

        String token = prefs.getString("token", null);
        tv = new TvClient(host(), port(), token);
        if (token != null) readAll();
    }

    View settingRow(Setting s) {
        LinearLayout r = row();
        r.setPadding(0, dp(2), 0, dp(2));
        TextView label = text(s.label, 15, FG);
        r.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        if (s.options != null) {
            Spinner sp = new Spinner(this, Spinner.MODE_DIALOG);
            sp.setAdapter(adapter(s.options));
            sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                    if (updatingUi) return;
                    String chosen = s.options[pos];
                    if (s.value == null || chosen.equals(String.valueOf(s.value))) return;
                    write(s, chosen);
                }
                @Override public void onNothingSelected(AdapterView<?> p) {}
            });
            s.spinner = sp;
            r.addView(sp, new LinearLayout.LayoutParams(dp(150), ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            Button minus = button("−", v -> step(s, -1));
            Button plus = button("+", v -> step(s, +1));
            if (!SMALL_RANGE.contains(s.key)) {       // hold to keep stepping
                repeatOnHold(minus, () -> step(s, -1));
                repeatOnHold(plus, () -> step(s, +1));
            }
            TextView val = text("–", 18, Color.WHITE);
            val.setGravity(Gravity.CENTER);
            val.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            val.setOnClickListener(v -> enterValue(s));
            s.valueView = val;
            r.addView(minus, new LinearLayout.LayoutParams(dp(56), dp(48)));
            r.addView(val, new LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
            r.addView(plus, new LinearLayout.LayoutParams(dp(56), dp(48)));
        }
        s.row = r;
        return r;
    }

    // ---- hold-to-repeat -----------------------------------------------------------------------
    // Press: one step at once. Hold: after 400 ms keep stepping, every 120 ms, then every 50 ms
    // after ten steps. Release stops. The coalescer turns the burst into one or two writes.
    // Narrow controls (shadow detail -5..5, gamma adjust -3..3) only step on taps.

    static final List<String> SMALL_RANGE = Arrays.asList("brightness", "gamma1886", "gamma2084", "gammahlg");

    void repeatOnHold(Button b, Runnable stepOnce) {
        final int[] count = {0};
        final Runnable[] tick = new Runnable[1];
        tick[0] = () -> {
            stepOnce.run();
            count[0]++;
            main.postDelayed(tick[0], count[0] < 10 ? 120 : 50);
        };
        b.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.setPressed(true);
                    count[0] = 0;
                    stepOnce.run();
                    main.postDelayed(tick[0], 400);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    main.removeCallbacks(tick[0]);
                    return true;
                default:
                    return true;
            }
        });
    }

    void showNumeric(Setting s, Integer v, boolean pending) {
        if (s.valueView == null) return;
        s.valueView.setText(v == null ? "–" : String.valueOf(v));
        s.valueView.setTextColor(pending ? PENDING : (s.available ? Color.WHITE : DIM));
    }

    ArrayAdapter<String> adapter(String[] options) {
        ArrayAdapter<String> ad = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, options) {
            @Override public View getView(int p, View cv, ViewGroup parent) {
                TextView t = (TextView) super.getView(p, cv, parent);
                t.setTextColor(FG);
                t.setTextSize(15);
                return t;
            }
        };
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        return ad;
    }

    /**
     * Gamma follows the content, like the TV menu:
     *   SDR   -> modes 2.2 / BT.1886, slider only for BT.1886
     *   HDR10 -> ST.2084 with its slider;  HLG -> HLG with its slider.
     * The TV's internal name for 2.2 is learned the first time it is read.
     */
    void updateGammaUi() {
        Setting mode = settings.get("gammamode");
        String v = mode.value == null ? null : String.valueOf(mode.value);
        String[] opts;
        String slider;
        if ("ST.2084".equals(v)) { opts = new String[]{"ST.2084"}; slider = "gamma2084"; }
        else if ("HLG".equals(v)) { opts = new String[]{"HLG"}; slider = "gammahlg"; }
        else {
            if (v != null && !v.equals("BT.1886")) prefs.edit().putString("gamma22", v).apply();
            opts = new String[]{prefs.getString("gamma22", "2.2"), "BT.1886"};
            slider = "BT.1886".equals(v) ? "gamma1886" : null;
        }
        if (!Arrays.equals(opts, mode.options)) {
            mode.options = opts;
            mode.spinner.setAdapter(adapter(opts));
        }
        int idx = v == null ? -1 : Arrays.asList(opts).indexOf(v);
        if (idx >= 0) mode.spinner.setSelection(idx, false);
        for (String k : new String[]{"gamma1886", "gamma2084", "gammahlg"}) {
            Setting g = settings.get(k);
            if (g.row != null) g.row.setVisibility(k.equals(slider) ? View.VISIBLE : View.GONE);
        }
    }

    void showValue(Setting s) {
        ui(() -> {
            updatingUi = true;
            if (s.spinner != null) {
                int idx = s.value == null ? -1 : Arrays.asList(s.options).indexOf(String.valueOf(s.value));
                if (idx >= 0) s.spinner.setSelection(idx, false);
                s.spinner.setEnabled(s.available);
                s.spinner.setAlpha(s.available ? 1f : 0.35f);
            } else if (s.valueView != null) {
                s.valueView.setText(s.value == null ? "–" : String.valueOf(s.value));
                s.valueView.setTextColor(s.available ? Color.WHITE : DIM);
            }
            if (s.key.equals("gammamode")) updateGammaUi();
            updatingUi = false;
        });
    }

    // ---- actions --------------------------------------------------------------------------

    String host() { return hostEdit.getText().toString().trim(); }

    int port() {
        try { return Integer.parseInt(portEdit.getText().toString().trim()); } catch (Exception e) { return 1516; }
    }

    void ensureClient() {
        if (!tv.host.equals(host()) || tv.port != port()) tv = new TvClient(host(), port(), prefs.getString("token", null));
        prefs.edit().putString("host", host()).putInt("port", port()).apply();
    }

    void pair() {
        ensureClient();
        setStatus("Pairing… accept the prompt on the TV", false);
        bg(() -> {
            try {
                String t = tv.pair();
                if (t == null) { setStatus("No token returned – accept the prompt and try again", true); return; }
                prefs.edit().putString("token", t).apply();
                setStatus("Paired", false);
                readAllNow();
            } catch (Exception e) {
                setStatus("Pair failed: " + e.getMessage(), true);
            }
        });
    }

    void readAll() {
        ensureClient();
        bg(this::readAllNow);
    }

    /** Runs on the worker thread. */
    /** Picture mode last read from the TV. Each mode (e.g. Movie vs Movie HDR) has its own settings. */
    volatile String currentMode;

    /** Worker thread: reads the picture mode, updates the header, and returns it (null if unreadable). */
    String readPictureMode() throws Exception {
        JSONObject pm = tv.call("pictureModeControl", null);
        JSONObject pmr = pm.optJSONObject("result");
        String mode = pmr != null ? pmr.optString("pictureMode", null) : null;
        String shown = mode != null ? mode : TvClient.errorOf(pm);
        ui(() -> pictureModeView.setText("Picture mode: " + shown));
        if (mode != null && currentMode != null && !mode.equals(currentMode)) {
            // SDR <-> HDR (or a manual mode change) swaps every setting: cached grids are stale.
            wb20Grid.loaded = false;
            cmsGrid.loaded = false;
        }
        if (mode != null) currentMode = mode;
        return mode;
    }

    void readAllNow() {
        long t0 = System.currentTimeMillis();
        try {
            mainLoadedMode = readPictureMode();

            readWb2();
            // One call returns contrast, brightness, sharpness, colour and tint.
            JSONObject vs = tv.call("getVideoStates", null).optJSONObject("result");
            for (Setting s : settings.values()) {
                if (WB2.equals(s.method)) continue;
                if (vs != null && vs.has(s.param) && s.options == null) {
                    s.value = vs.get(s.param);
                    s.available = true;
                    showValue(s);
                } else if (s.valueView != null || s.spinner != null) {
                    readOne(s);   // controls without a widget (grid selectors) are read by their grid
                }
            }
            setStatus("Read all in " + (System.currentTimeMillis() - t0) + " ms", false);
        } catch (Exception e) {
            setStatus("Read failed: " + e.getMessage(), true);
        }
    }

    void readOne(Setting s) throws Exception {
        if (s == null) return;
        JSONObject r = tv.call(s.method, null);
        JSONObject res = r.optJSONObject("result");
        if (res != null && res.has(s.param)) {
            s.value = res.get(s.param);
            s.available = true;
        } else {
            s.available = false;
        }
        showValue(s);
    }

    void readWb2() throws Exception {
        JSONObject r = tv.call(WB2, null);
        JSONObject res = r.optJSONObject("result");
        for (String k : WB2_KEYS) {
            Setting s = settings.get("wb2." + k);
            if (res != null && res.has(k)) { s.value = res.get(k); s.available = true; }
            else s.available = false;
            showValue(s);
        }
    }

    void step(Setting s, int delta) {
        Integer base = target("s:" + s.key, s.value instanceof Number ? ((Number) s.value).intValue() : null);
        if (base == null) { setStatus(s.label + ": no value read yet", true); return; }
        requestSetting(s, base + delta);
    }

    void enterValue(Setting s) {
        EditText e = edit(s.value == null ? "" : String.valueOf(s.value),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
        new AlertDialog.Builder(this)
                .setTitle(s.label)
                .setView(e)
                .setPositiveButton("Set", (d, w) -> {
                    try { requestSetting(s, Integer.parseInt(e.getText().toString().trim())); }
                    catch (NumberFormatException ex) { setStatus("Not a number", true); }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Numeric controls go through the coalescer. */
    void requestSetting(Setting s, int value) {
        request("s:" + s.key, s.label, value, (v, pending) -> showNumeric(s, v, pending), v -> sendSetting(s, v));
    }

    /** Worker thread: one write; the TV's echo replaces a separate read-back. */
    Result sendSetting(Setting s, int value) throws Exception {
        JSONObject p = new JSONObject();
        if (WB2.equals(s.method)) {
            // 2-point WB is written as all six values together; use pending targets for the others.
            for (String k : WB2_KEYS) {
                Setting o = settings.get("wb2." + k);
                Integer cur = o.value instanceof Number ? ((Number) o.value).intValue() : null;
                Integer t = o == s ? Integer.valueOf(value) : target("s:" + o.key, cur);
                if (t != null) p.put(k, t);
            }
        } else {
            p.put(s.param, value);
        }
        JSONObject resp = tv.call(s.method, p);
        Result r = new Result();
        r.error = TvClient.errorOf(resp);
        Integer echo = echoed(resp, s.param);
        if (echo != null && r.error == null) {
            s.value = echo;
            if (WB2.equals(s.method)) {           // the echo may carry all six
                for (String k : WB2_KEYS) {
                    Integer e = echoed(resp, k);
                    Setting o = settings.get("wb2." + k);
                    if (e != null && o != s && target("s:" + o.key, null) == null) { o.value = e; showValue(o); }
                }
            }
        } else {
            readOne(s.method.equals(WB2) ? null : s);
            if (WB2.equals(s.method)) readWb2();
        }
        r.value = s.value instanceof Number ? ((Number) s.value).intValue() : null;
        return r;
    }

    /** Option (spinner) controls: written straight away. */
    void write(Setting s, Object value) {
        bg(() -> {
            long t0 = System.currentTimeMillis();
            try {
                JSONObject resp = tv.call(s.method, new JSONObject().put(s.param, value));
                String err = TvClient.errorOf(resp);
                long ms = System.currentTimeMillis() - t0;
                JSONObject res = resp.optJSONObject("result");
                if (err == null && res != null && res.has(s.param)) { s.value = res.get(s.param); showValue(s); }
                else readOne(s);
                if (s.key.equals("wb20mode")) loadGridNow(wb20Grid, 0);
                else if (s.key.equals("colorspace")) loadGridNow(cmsGrid, 0);
                else if (REREAD_ALL.contains(s.key)) readAllNow();
                if (err != null) setStatus(s.label + " → " + value + " ✗ " + err, true);
                else setStatus(s.label + " → " + s.value + " ✓ " + ms + " ms", false);
            } catch (Exception e) {
                setStatus(s.label + " failed: " + e.getMessage(), true);
            }
        });
    }

    // ---- tabs + grids (all 20-point steps / all CMS colours on one page) ---------------------

    Button[] tabButtons;
    ScrollView[] pages;
    int currentTab = 0;
    Grid wb20Grid, cmsGrid;

    void showTab(int idx) {
        currentTab = idx;
        for (int i = 0; i < 3; i++) {
            pages[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            tabButtons[i].setTextColor(i == idx ? ACCENT : DIM);
        }
        if (idx == 0) refreshMain();
        if (idx == 1) refreshGrid(wb20Grid);
        if (idx == 2) refreshGrid(cmsGrid);
    }

    /**
     * Opening a grid tab costs two calls when nothing changed: read the picture mode and the
     * grid's mode switch (20 point mode / Colour Space). If the picture mode changed since the
     * grid was loaded (e.g. SDR -> HDR), the whole grid is reloaded.
     */
    void refreshGrid(Grid g) {
        if (!g.loaded) { loadGrid(g); return; }
        ensureClient();
        int start = firstVisibleRow(g);
        bg(() -> {
            try {
                String mode = readPictureMode();
                if (!g.loaded || mode == null || !mode.equals(g.loadedMode)) {
                    setStatus("Picture mode is now " + mode + " – reloading…", false);
                    loadGridNow(g, start);
                } else {
                    readOne(settings.get(g.modeKey));
                }
            } catch (Exception e) {
                setStatus("Read failed: " + e.getMessage(), true);
            }
        });
    }

    volatile String mainLoadedMode;

    /** Back on Main: one call to check the picture mode; re-read everything only if it changed. */
    void refreshMain() {
        if (tv == null || tv.token == null || mainLoadedMode == null) return;
        bg(() -> {
            try {
                String mode = readPictureMode();
                if (mode != null && !mode.equals(mainLoadedMode)) {
                    setStatus("Picture mode is now " + mode + " – reloading…", false);
                    readAllNow();
                }
            } catch (Exception e) {
                setStatus("Read failed: " + e.getMessage(), true);
            }
        });
    }

    int firstVisibleRow(Grid g) {
        int scrollY = pages[g == wb20Grid ? 1 : 2].getScrollY();
        for (int i = 0; i < g.rowViews.length; i++) if (g.rowViews[i].getBottom() > scrollY) return i;
        return 0;
    }

    /** A selector (20-point interval or CMS colour) whose every option has its own R/G/B values. */
    class Grid {
        final String title, modeKey;
        final Setting selector;
        final String[] options;
        final Setting[] rgb = new Setting[3];
        final Integer[][] vals;
        final TextView[][] cells;
        final TextView[] rowLabels;
        boolean loaded = false;
        int lastRow = -1;
        String selected;          // row the TV has selected (worker thread only); null = unknown
        String loadedMode;        // picture mode the values were read in
        View[] rowViews;

        Grid(String title, String modeKey, String selectorKey, String[] options, String[] rgbKeys) {
            this.title = title;
            this.modeKey = modeKey;
            this.selector = settings.get(selectorKey);
            this.options = options;
            for (int c = 0; c < 3; c++) rgb[c] = settings.get(rgbKeys[c]);
            vals = new Integer[options.length][3];
            cells = new TextView[options.length][3];
            rowLabels = new TextView[options.length];
            rowViews = new View[options.length];
        }
    }

    View buildGridPage(Grid g) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        TextView h = text(g.title, 15, ACCENT);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        h.setPadding(0, dp(10), 0, dp(4));
        page.addView(h);
        page.addView(settingRow(settings.get(g.modeKey)));
        page.addView(button(g == wb20Grid ? "Reset all 20 points to 0" : "Reset all colours to 50", v -> confirmResetGrid(g)));

        LinearLayout head = row();
        head.addView(text("", 13, DIM), new LinearLayout.LayoutParams(dp(58), ViewGroup.LayoutParams.WRAP_CONTENT));
        String[] cols = {"Red", "Green", "Blue"};
        int[] colColors = {Color.rgb(230, 90, 90), Color.rgb(90, 200, 110), Color.rgb(100, 150, 240)};
        for (int c = 0; c < 3; c++) {
            TextView t = text(cols[c], 13, colColors[c]);
            t.setGravity(Gravity.CENTER);
            head.addView(t, weight());
        }
        page.addView(head);

        for (int i = 0; i < g.options.length; i++) {
            final int ri = i;
            LinearLayout r = row();
            r.setPadding(0, dp(1), 0, dp(1));
            TextView label = text(g.options[i], 14, FG);
            label.setTypeface(Typeface.MONOSPACE);
            g.rowLabels[i] = label;
            r.addView(label, new LinearLayout.LayoutParams(dp(58), ViewGroup.LayoutParams.WRAP_CONTENT));
            for (int c = 0; c < 3; c++) {
                final int ci = c;
                LinearLayout cell = row();
                cell.setGravity(Gravity.CENTER);
                Button minus = smallButton("−", v -> gridStep(g, ri, ci, -1));
                Button plus = smallButton("+", v -> gridStep(g, ri, ci, +1));
                repeatOnHold(minus, () -> gridStep(g, ri, ci, -1));
                repeatOnHold(plus, () -> gridStep(g, ri, ci, +1));
                TextView val = text("–", 16, DIM);
                val.setGravity(Gravity.CENTER);
                val.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                val.setOnClickListener(v -> gridEnter(g, ri, ci));
                g.cells[i][c] = val;
                cell.addView(minus, new LinearLayout.LayoutParams(dp(30), dp(40)));
                cell.addView(val, new LinearLayout.LayoutParams(dp(36), ViewGroup.LayoutParams.WRAP_CONTENT));
                cell.addView(plus, new LinearLayout.LayoutParams(dp(30), dp(40)));
                r.addView(cell, weight());
            }
            g.rowViews[i] = r;
            page.addView(r);
        }

        TextView hint = text("Tap −/+ to step 1, hold to keep stepping, tap a number to type it. "
                + "Read reloads every row.", 12, DIM);
        hint.setPadding(0, dp(8), 0, dp(8));
        page.addView(hint);
        return page;
    }

    Button smallButton(String label, View.OnClickListener l) {
        Button b = button(label, l);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(0, 0, 0, 0);
        return b;
    }

    void showCell(Grid g, int i, int c) {
        ui(() -> showCell(g, i, c, g.vals[i][c], false));
    }

    void showCell(Grid g, int i, int c, Integer v, boolean pending) {
        g.cells[i][c].setText(v == null ? "–" : String.valueOf(v));
        g.cells[i][c].setTextColor(pending ? PENDING : (v == null ? DIM : Color.WHITE));
    }

    void markRow(Grid g, int i) {
        ui(() -> {
            for (int k = 0; k < g.rowLabels.length; k++) g.rowLabels[k].setTextColor(k == i ? ACCENT : FG);
        });
        g.lastRow = i;
    }

    void loadGrid(Grid g) {
        ensureClient();
        setStatus("Loading " + g.options.length + " rows…", false);
        // Start from the first row on screen so what you see fills in first.
        final int start = firstVisibleRow(g);
        bg(() -> loadGridNow(g, start));
    }

    /** Worker thread: steps the selector through every option and reads R/G/B for each. */
    void loadGridNow(Grid g, int start) {
        long t0 = System.currentTimeMillis();
        try {
            String mode = readPictureMode();
            readOne(settings.get(g.modeKey));
            JSONObject cur = tv.call(g.selector.method, null).optJSONObject("result");
            String original = cur != null ? cur.optString(g.selector.param, null) : null;
            int refused = 0;
            int n = g.options.length;
            for (int step = 0; step < n; step++) {
                int i = (start + step) % n;
                boolean ok = TvClient.errorOf(tv.call(g.selector.method,
                        new JSONObject().put(g.selector.param, g.options[i]))) == null;
                for (int c = 0; c < 3; c++) {
                    Integer v = null;
                    if (ok) {
                        JSONObject r = tv.call(g.rgb[c].method, null).optJSONObject("result");
                        if (r != null && r.opt(g.rgb[c].param) instanceof Number)
                            v = ((Number) r.opt(g.rgb[c].param)).intValue();
                    }
                    g.vals[i][c] = v;
                    showCell(g, i, c);
                }
                if (!ok) refused++;
            }
            int back = original == null ? -1 : Arrays.asList(g.options).indexOf(original);
            g.selected = null;
            if (back >= 0 && TvClient.errorOf(tv.call(g.selector.method,
                    new JSONObject().put(g.selector.param, original))) == null) {
                g.selected = original;
                markRow(g, back);
            }
            g.loaded = true;
            g.loadedMode = mode;
            long ms = System.currentTimeMillis() - t0;
            if (refused == g.options.length)
                setStatus("TV refused row selection – check " + settings.get(g.modeKey).label, true);
            else
                setStatus("Loaded " + (g.options.length - refused) + " rows in " + ms + " ms", refused > 0);
        } catch (Exception e) {
            setStatus("Load failed: " + e.getMessage(), true);
        }
    }

    String cellId(Grid g, int i, int c) { return (g == wb20Grid ? "w:" : "c:") + i + ":" + c; }

    void gridStep(Grid g, int i, int c, int delta) {
        Integer base = target(cellId(g, i, c), g.vals[i][c]);
        if (base == null) { setStatus("No value for that cell yet – tap Read", true); return; }
        gridRequest(g, i, c, base + delta);
    }

    void gridEnter(Grid g, int i, int c) {
        Integer v = g.vals[i][c];
        EditText e = edit(v == null ? "" : String.valueOf(v),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
        new AlertDialog.Builder(this)
                .setTitle(g.options[i] + " " + g.rgb[c].label)
                .setView(e)
                .setPositiveButton("Set", (d, w) -> {
                    try { gridRequest(g, i, c, Integer.parseInt(e.getText().toString().trim())); }
                    catch (NumberFormatException ex) { setStatus("Not a number", true); }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    void gridRequest(Grid g, int i, int c, int value) {
        request(cellId(g, i, c), g.options[i] + " " + g.rgb[c].label, value,
                (v, pending) -> showCell(g, i, c, v, pending), v -> gridSend(g, i, c, v));
    }

    /** Worker thread: select the row only if it isn't already selected, write, use the echo. */
    Result gridSend(Grid g, int i, int c, int value) throws Exception {
        Result r = new Result();
        String opt = g.options[i];
        if (!opt.equals(g.selected)) {
            g.selected = null;
            String err = TvClient.errorOf(tv.call(g.selector.method, new JSONObject().put(g.selector.param, opt)));
            if (err != null) { r.error = "can't select row: " + err; r.value = g.vals[i][c]; return r; }
            g.selected = opt;
            markRow(g, i);
        }
        Setting ch = g.rgb[c];
        JSONObject resp = tv.call(ch.method, new JSONObject().put(ch.param, value));
        r.error = TvClient.errorOf(resp);
        Integer echo = echoed(resp, ch.param);
        if (echo == null || r.error != null) {
            JSONObject rr = tv.call(ch.method, null).optJSONObject("result");
            echo = rr != null && rr.opt(ch.param) instanceof Number ? ((Number) rr.opt(ch.param)).intValue() : g.vals[i][c];
        }
        g.vals[i][c] = echo;
        r.value = echo;
        return r;
    }

    // ---- resets + disconnect ------------------------------------------------------------------
    // There is no IP command for the TV's own "Reset" in White Balance, so these write 0 to every value
    // (which is what that reset does). Run Backup first if you might want the old values back.

    void confirm(String title, String message, String action, Runnable r) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(action, (d, w) -> r.run())
                .setNegativeButton("Cancel", null)
                .show();
    }

    void confirmResetWb2() {
        confirm("Reset 2-point white balance?",
                "Sets all six gains and offsets to 0 in the current picture mode (" + currentMode + ").",
                "Reset", () -> {
                    ensureClient();
                    bg(() -> {
                        try {
                            JSONObject p = new JSONObject();
                            for (String k : WB2_KEYS) p.put(k, 0);
                            String err = TvClient.errorOf(tv.call(WB2, p));
                            readWb2();
                            if (err != null) setStatus("Reset 2-point ✗ " + err, true);
                            else setStatus("2-point white balance reset to 0", false);
                        } catch (Exception e) {
                            setStatus("Reset failed: " + e.getMessage(), true);
                        }
                    });
                });
    }

    // Grid resets. 20-point white balance resets to 0, CMS to 50 (the TV's defaults). Each grid
    // unlocks itself for the reset (20 point mode On / Colour Space Custom) and then puts the
    // switch back to what it was, so it works from any state.

    int resetValue(Grid g) { return g == wb20Grid ? 0 : 50; }
    String unlockValue(Grid g) { return g == wb20Grid ? "On" : "Custom"; }
    String gridName(Grid g) { return g == wb20Grid ? "20-point" : "CMS"; }

    void confirmResetGrid(Grid g) {
        String what = g == wb20Grid ? "Red, Green and Blue at every 20-point step" : "Red, Green and Blue of all 6 CMS colours";
        confirm("Reset " + gridName(g) + "?",
                "Sets " + what + " to " + resetValue(g) + " in the current picture mode (" + currentMode + ").",
                "Reset", () -> {
                    ensureClient();
                    bg(() -> resetGridNow(g));
                });
    }

    /** Worker thread. Skips cells already at the reset value, so a partly reset grid only costs what's left. */
    void resetGridNow(Grid g) {
        int target = resetValue(g);
        long t0 = System.currentTimeMillis();
        int writes = 0;
        String switchKey = g.modeKey;
        Object before = null;
        boolean unlocked = false;
        try {
            String mode = readPictureMode();
            before = readValue(switchKey);
            if (!unlockValue(g).equals(String.valueOf(before))) {
                String e = writeValue(switchKey, unlockValue(g));
                if (e != null) { setStatus("Reset " + gridName(g) + " ✗ couldn't unlock: " + e, true); return; }
                unlocked = true;
            }
            if (!g.loaded || mode == null || !mode.equals(g.loadedMode) || unlocked) loadGridNow(g, 0);
            for (int i = 0; i < g.options.length; i++) {
                boolean done = true;
                for (int c = 0; c < 3; c++) if (g.vals[i][c] == null || g.vals[i][c] != target) done = false;
                if (done) continue;
                setStatus("Resetting " + g.options[i] + "…", false);
                String err = TvClient.errorOf(tv.call(g.selector.method,
                        new JSONObject().put(g.selector.param, g.options[i])));
                if (err != null) {
                    g.selected = null;
                    setStatus("Reset stopped at " + g.options[i] + " ✗ " + err, true);
                    return;
                }
                g.selected = g.options[i];
                markRow(g, i);
                for (int c = 0; c < 3; c++) {
                    if (g.vals[i][c] != null && g.vals[i][c] == target) continue;
                    Setting ch = g.rgb[c];
                    JSONObject resp = tv.call(ch.method, new JSONObject().put(ch.param, target));
                    writes++;
                    Integer echo = echoed(resp, ch.param);
                    if (echo == null) {
                        JSONObject rr = tv.call(ch.method, null).optJSONObject("result");
                        echo = rr != null && rr.opt(ch.param) instanceof Number ? ((Number) rr.opt(ch.param)).intValue() : null;
                    }
                    g.vals[i][c] = echo;
                    showCell(g, i, c);
                }
            }
            setStatus(gridName(g) + " reset to " + target + " (" + writes + " writes, "
                    + (System.currentTimeMillis() - t0) + " ms)", false);
        } catch (Exception e) {
            setStatus("Reset failed: " + e.getMessage(), true);
        } finally {
            if (unlocked) {
                try {
                    writeValue(switchKey, before);
                    readOne(settings.get(switchKey));
                } catch (Exception ignored) {}
            }
        }
    }

    void confirmDisconnect() {
        confirm("Disconnect from the TV?",
                "Forgets the pairing on this phone. Tap Pair to connect again. "
                        + "(To remove the phone on the TV too: Settings → Connection → External Device Manager → Device Connection Manager.)",
                "Disconnect", this::disconnect);
    }

    void disconnect() {
        exec.shutdownNow();                                   // drop any queued TV calls
        exec = Executors.newSingleThreadExecutor();
        main.removeCallbacksAndMessages(null);                // drop pending coalesced writes
        slots.clear();
        prefs.edit().remove("token").apply();
        tv.token = null;
        currentMode = null;
        mainLoadedMode = null;
        pictureModeView.setText("Picture mode: –");
        for (Setting st : settings.values()) { st.value = null; st.available = true; showValue(st); }
        for (Grid g : new Grid[]{wb20Grid, cmsGrid}) {
            g.loaded = false;
            g.selected = null;
            g.loadedMode = null;
            for (int i = 0; i < g.options.length; i++) for (int c = 0; c < 3; c++) { g.vals[i][c] = null; showCell(g, i, c); }
        }
        setStatus("Disconnected – tap Pair to connect again", false);
    }

    // ---- backup / restore -------------------------------------------------------------------
    // A backup holds every setting of the current picture mode, including the ones the TV locks
    // in that mode: Backup and Restore briefly switch 20 point mode On, Colour Space to Custom and
    // (in SDR) Gamma to BT.1886 to reach them, then put each switch back to its own value.

    /** Values with special handling: mode switches, grid selectors/cells and gamma adjusts. */
    static final List<String> SPECIAL = Arrays.asList("wb20mode", "colorspace", "gammamode",
            "wb20interval", "wb20red", "wb20green", "wb20blue",
            "cmscolor", "cmsred", "cmsgreen", "cmsblue", "gamma1886", "gamma2084", "gammahlg");
    static final String[] WB20_RGB = {"wb20red", "wb20green", "wb20blue"};
    static final String[] CMS_RGB = {"cmsred", "cmsgreen", "cmsblue"};

    static String contentOf(String gammaMode) {
        if ("ST.2084".equals(gammaMode)) return "HDR10";
        if ("HLG".equals(gammaMode)) return "HLG";
        return "SDR";
    }

    /** Worker thread: the setting's current value, or null if the TV won't say. */
    Object readValue(String key) throws Exception {
        Setting st = settings.get(key);
        JSONObject r = tv.call(st.method, null).optJSONObject("result");
        return r != null && r.has(st.param) ? r.get(st.param) : null;
    }

    /** Worker thread: writes one setting; returns null when accepted, else the error. */
    String writeValue(String key, Object value) throws Exception {
        Setting st = settings.get(key);
        return TvClient.errorOf(tv.call(st.method, new JSONObject().put(st.param, value)));
    }

    // ---- backup

    void backup() {
        ensureClient();
        bg(() -> {
            try {
                String mode = readPictureMode();
                Object gm = readValue("gammamode");
                String def = (mode == null ? "Backup" : mode) + " " + contentOf(gm == null ? null : String.valueOf(gm)) + " "
                        + new SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.US).format(new Date());
                ui(() -> {
                    EditText e = edit(def, InputType.TYPE_CLASS_TEXT);
                    new AlertDialog.Builder(this)
                            .setTitle("Backup name")
                            .setView(e)
                            .setPositiveButton("Save", (d, w) -> {
                                String name = e.getText().toString().trim();
                                bg(() -> backupNow(name.isEmpty() ? def : name));
                            })
                            .setNegativeButton("Cancel", null)
                            .show();
                });
            } catch (Exception e) {
                setStatus("Backup failed: " + e.getMessage(), true);
            }
        });
    }

    /** Worker thread. */
    void backupNow(String name) {
        setStatus("Backing up…", false);
        long t0 = System.currentTimeMillis();
        List<String> missed = new ArrayList<>();
        try {
            JSONObject out = new JSONObject();
            String mode = readPictureMode();
            out.put("name", name);
            out.put("created", new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date()));
            out.put("pictureMode", mode);
            out.put("format", 2);

            JSONObject wb2 = tv.call(WB2, null).optJSONObject("result");
            if (wb2 != null) { wb2.remove("AccessToken"); out.put("wb2", wb2); } else missed.add("2-point WB");

            JSONObject plain = new JSONObject();
            for (Setting st : settings.values()) {
                if (WB2.equals(st.method) || (SPECIAL.contains(st.key) && !isSwitch(st.key))) continue;
                Object v = readValue(st.key);
                if (v != null) plain.put(st.key, v); else missed.add(st.label);
            }
            String gm = plain.has("gammamode") ? plain.getString("gammamode") : null;
            String content = contentOf(gm);
            out.put("content", content);

            // Gamma adjust. In SDR the BT.1886 slider only exists while Gamma is BT.1886.
            if (content.equals("SDR")) {
                boolean temp = gm != null && !gm.equals("BT.1886") && writeValue("gammamode", "BT.1886") == null;
                Object v = readValue("gamma1886");
                if (v != null) plain.put("gamma1886", v); else missed.add("BT.1886 adjust");
                if (temp) writeValue("gammamode", gm);
            } else {
                String k = content.equals("HDR10") ? "gamma2084" : "gammahlg";
                Object v = readValue(k);
                if (v != null) plain.put(k, v); else missed.add(settings.get(k).label);
            }

            // 20-point WB: needs 20 point mode On to step through the points.
            String wbMode = plain.optString("wb20mode", null);
            boolean wbTemp = !"On".equals(wbMode) && writeValue("wb20mode", "On") == null;
            Object interval = readValue("wb20interval");
            if (interval != null) plain.put("wb20interval", interval);
            JSONObject wb20 = sweep("wb20interval", INTERVALS, WB20_RGB);
            if (wb20.length() < INTERVALS.length) missed.add("20-point WB (" + wb20.length() + "/20)");
            out.put("wb20points", wb20);
            if (wbTemp) writeValue("wb20mode", wbMode);

            // CMS: needs Colour Space = Custom.
            String cs = plain.optString("colorspace", null);
            boolean csTemp = !"Custom".equals(cs) && writeValue("colorspace", "Custom") == null;
            Object cmsColor = readValue("cmscolor");
            if (cmsColor != null) plain.put("cmscolor", cmsColor);
            JSONObject cms = sweep("cmscolor", CMS_COLORS, CMS_RGB);
            if (cms.length() < CMS_COLORS.length) missed.add("CMS (" + cms.length() + "/6)");
            out.put("cmspoints", cms);
            if (csTemp) writeValue("colorspace", cs);

            out.put("settings", plain);
            String file = "backup_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".json";
            Files.write(new File(getFilesDir(), file).toPath(), out.toString(2).getBytes(StandardCharsets.UTF_8));
            long ms = System.currentTimeMillis() - t0;
            if (missed.isEmpty()) setStatus("Saved \"" + name + "\" (" + ms + " ms)", false);
            else setStatus("Saved \"" + name + "\", couldn't read: " + shortList(missed), true);
        } catch (Exception e) {
            setStatus("Backup failed: " + e.getMessage(), true);
        }
    }

    static boolean isSwitch(String key) {
        return key.equals("wb20mode") || key.equals("colorspace") || key.equals("gammamode");
    }

    static String shortList(List<String> items) {
        if (items.size() <= 5) return String.join(", ", items);
        return String.join(", ", items.subList(0, 5)) + " +" + (items.size() - 5) + " more";
    }

    /** Steps a selector (20-point interval or CMS colour) through every option and reads R/G/B at each. */
    JSONObject sweep(String selectorKey, String[] options, String[] rgbKeys) throws Exception {
        Setting sel = settings.get(selectorKey);
        JSONObject res = tv.call(sel.method, null).optJSONObject("result");
        String original = res != null ? res.optString(sel.param, null) : null;
        JSONObject points = new JSONObject();
        for (String opt : options) {
            if (TvClient.errorOf(tv.call(sel.method, new JSONObject().put(sel.param, opt))) != null) continue;
            JSONObject rgb = new JSONObject();
            for (String k : rgbKeys) {
                Setting st = settings.get(k);
                JSONObject r = tv.call(st.method, null).optJSONObject("result");
                if (r != null && r.has(st.param)) rgb.put(k, r.get(st.param));
            }
            points.put(opt, rgb);
        }
        if (original != null) tv.call(sel.method, new JSONObject().put(sel.param, original));
        wb20Grid.selected = null;
        cmsGrid.selected = null;
        return points;
    }

    // ---- list / restore / delete

    static class BackupInfo {
        File file;
        String name, pictureMode, content, created;
    }

    List<BackupInfo> listBackups() {
        List<BackupInfo> list = new ArrayList<>();
        File[] files = getFilesDir().listFiles((d, n) -> n.startsWith("backup_") && n.endsWith(".json"));
        if (files == null) return list;
        Arrays.sort(files, (x, y) -> y.getName().compareTo(x.getName()));
        for (File f : files) {
            BackupInfo b = new BackupInfo();
            b.file = f;
            try {
                JSONObject j = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
                b.name = j.optString("name", null);
                b.pictureMode = j.optString("pictureMode", null);
                b.content = j.optString("content", null);
                b.created = j.optString("created", null);
            } catch (Exception ignored) {}
            if (b.name == null || b.name.isEmpty()) b.name = f.getName().replace(".json", "");
            list.add(b);
        }
        return list;
    }

    void chooseRestore() {
        List<BackupInfo> list = listBackups();
        if (list.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("Backups")
                    .setMessage("No backups on this phone yet. Tap Backup to make one, or import a saved .json file.")
                    .setPositiveButton("Import…", (d, w) -> startImport())
                    .setNegativeButton("Close", null)
                    .show();
            return;
        }
        String[] labels = new String[list.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = list.get(i).name;
        new AlertDialog.Builder(this)
                .setTitle("Backups")
                .setItems(labels, (d, i) -> backupActions(list.get(i)))
                .setPositiveButton("Import…", (d, w) -> startImport())
                .setNegativeButton("Close", null)
                .show();
    }

    // ---- export / import (Android's file picker: Downloads, Google Drive, …) ------------------

    static final int REQ_EXPORT = 41, REQ_IMPORT = 42;
    File pendingExport;
    String pendingExportName;

    void startExport(BackupInfo b) {
        pendingExport = b.file;
        pendingExportName = b.name;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/json");
        i.putExtra(Intent.EXTRA_TITLE, "SamsungCal " + safeFileName(b.name) + ".json");
        startActivityForResult(i, REQ_EXPORT);
    }

    void startImport() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");   // some pickers label .json files as text or octet-stream
        startActivityForResult(i, REQ_IMPORT);
    }

    /** Letters, digits, spaces and . _ - only, so the name is safe on any storage. */
    static String safeFileName(String name) {
        String n = name.replaceAll("[^\\p{L}\\p{N} ._-]", "-").trim();
        return n.isEmpty() ? "backup" : n;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (requestCode == REQ_EXPORT && pendingExport != null) {
            File src = pendingExport;
            String name = pendingExportName;
            new Thread(() -> {
                try (OutputStream os = getContentResolver().openOutputStream(uri, "wt")) {
                    os.write(Files.readAllBytes(src.toPath()));
                    setStatus("Exported \"" + name + "\"", false);
                } catch (Exception e) {
                    setStatus("Export failed: " + e.getMessage(), true);
                }
            }).start();
        } else if (requestCode == REQ_IMPORT) {
            new Thread(() -> importFrom(uri)).start();
        }
    }

    void importFrom(Uri uri) {
        try (InputStream is = getContentResolver().openInputStream(uri)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) {
                bo.write(buf, 0, n);
                if (bo.size() > 1_000_000) throw new Exception("file is too large to be a backup");
            }
            JSONObject j = new JSONObject(bo.toString("UTF-8"));
            if (!j.has("settings") && !j.has("wb2")) throw new Exception("not a Samsung Cal backup");
            if (j.optString("name", "").isEmpty()) {
                String last = uri.getLastPathSegment();
                j.put("name", last == null ? "Imported backup" : last.replaceAll(".*[/:]", "").replaceAll("\\.json$", ""));
            }
            String file = "backup_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".json";
            File out = new File(getFilesDir(), file);
            for (int k = 1; out.exists(); k++) out = new File(getFilesDir(), file.replace(".json", "_" + k + ".json"));
            Files.write(out.toPath(), j.toString(2).getBytes(StandardCharsets.UTF_8));
            setStatus("Imported \"" + j.optString("name") + "\" – open Backups to restore it", false);
        } catch (Exception e) {
            setStatus("Import failed: " + e.getMessage(), true);
        }
    }

    void backupActions(BackupInfo b) {
        String taken = (b.pictureMode == null ? "unknown mode" : b.pictureMode)
                + (b.content == null ? "" : " (" + b.content + ")");
        String now = currentMode == null ? "unknown (tap Read)" : currentMode;
        String msg = "Taken in: " + taken + (b.created == null ? "" : "\nCreated: " + b.created)
                + "\nTV is now in: " + now
                + (b.pictureMode != null && currentMode != null && !b.pictureMode.equals(currentMode)
                    ? "\n\n⚠ Different picture mode: the values will be written into " + currentMode + "." : "");
        new AlertDialog.Builder(this)
                .setTitle(b.name)
                .setMessage(msg)
                .setPositiveButton("Restore", (d, w) -> { ensureClient(); bg(() -> restoreNow(b)); })
                .setNeutralButton("Export…", (d, w) -> startExport(b))
                .setNegativeButton("Delete", (d, w) -> confirm("Delete backup?", "\"" + b.name + "\" will be removed from this phone.",
                        "Delete", () -> setStatus(b.file.delete() ? "Deleted \"" + b.name + "\"" : "Couldn't delete \"" + b.name + "\"",
                                b.file.exists())))
                .show();
    }

    /** Worker thread. */
    void restoreNow(BackupInfo b) {
        setStatus("Restoring \"" + b.name + "\"…", false);
        long t0 = System.currentTimeMillis();
        List<String> refused = new ArrayList<>();
        int[] ok = {0};
        try {
            JSONObject in = new JSONObject(new String(Files.readAllBytes(b.file.toPath()), StandardCharsets.UTF_8));
            JSONObject plain = in.optJSONObject("settings");
            if (plain == null) plain = new JSONObject();
            readPictureMode();

            // 1. Ordinary settings.
            for (Setting st : settings.values()) {
                if (WB2.equals(st.method) || SPECIAL.contains(st.key) || !plain.has(st.key)) continue;
                tally(writeValue(st.key, plain.get(st.key)), st.label, ok, refused);
            }

            // 2. 2-point white balance (all six together).
            JSONObject wb2 = in.optJSONObject("wb2");
            if (wb2 != null) {
                JSONObject p = new JSONObject();
                for (String k : WB2_KEYS) if (wb2.has(k)) p.put(k, wb2.get(k));
                tally(TvClient.errorOf(tv.call(WB2, p)), "2-point WB", ok, refused);
            }

            // 3. Gamma, only when the TV shows the same kind of content as the backup.
            Object curGm = readValue("gammamode");
            String curContent = contentOf(curGm == null ? null : String.valueOf(curGm));
            String savedGm = plain.optString("gammamode", null);
            String savedContent = in.optString("content", contentOf(savedGm));
            if (!savedContent.equals(curContent)) {
                refused.add("gamma (backup is " + savedContent + ", TV shows " + curContent + ")");
            } else if (curContent.equals("SDR")) {
                if (plain.has("gamma1886")) {
                    String e = writeValue("gammamode", "BT.1886");
                    if (e == null) tally(writeValue("gamma1886", plain.get("gamma1886")), "BT.1886 adjust", ok, refused);
                    else refused.add("BT.1886 adjust");
                }
                if (savedGm != null) tally(writeValue("gammamode", savedGm), "Gamma", ok, refused);
            } else {
                String k = curContent.equals("HDR10") ? "gamma2084" : "gammahlg";
                if (plain.has(k)) tally(writeValue(k, plain.get(k)), settings.get(k).label, ok, refused);
            }

            // 4. 20-point WB: unlock, write every point, then restore the switch and selected step.
            JSONObject wb20 = in.optJSONObject("wb20points");
            if (wb20 != null && wb20.length() > 0) {
                String e = writeValue("wb20mode", "On");
                if (e != null) refused.add("20-point WB (" + e + ")");
                else restorePoints(wb20, "wb20interval", "20pt ", ok, refused);
            }
            if (plain.has("wb20interval")) writeValue("wb20interval", plain.get("wb20interval"));
            if (plain.has("wb20mode")) tally(writeValue("wb20mode", plain.get("wb20mode")), "20 point mode", ok, refused);

            // 5. CMS: unlock with Custom, write every colour, then restore Colour Space and selection.
            JSONObject cms = in.optJSONObject("cmspoints");
            if (cms != null && cms.length() > 0) {
                String e = writeValue("colorspace", "Custom");
                if (e != null) refused.add("CMS (" + e + ")");
                else restorePoints(cms, "cmscolor", "CMS ", ok, refused);
            }
            if (plain.has("cmscolor")) writeValue("cmscolor", plain.get("cmscolor"));
            if (plain.has("colorspace")) tally(writeValue("colorspace", plain.get("colorspace")), "Colour Space", ok, refused);

            wb20Grid.loaded = false;
            cmsGrid.loaded = false;
            wb20Grid.selected = null;
            cmsGrid.selected = null;
            readAllNow();
            if (currentTab == 1) loadGridNow(wb20Grid, 0);
            if (currentTab == 2) loadGridNow(cmsGrid, 0);
            long ms = System.currentTimeMillis() - t0;
            if (refused.isEmpty()) setStatus("Restored \"" + b.name + "\": " + ok[0] + " values (" + ms + " ms)", false);
            else setStatus("Restored " + ok[0] + " values; not restored: " + shortList(refused), true);
        } catch (Exception e) {
            setStatus("Restore failed: " + e.getMessage(), true);
        }
    }

    static void tally(String err, String label, int[] ok, List<String> refused) {
        if (err == null) ok[0]++; else refused.add(label);
    }

    void restorePoints(JSONObject points, String selectorKey, String prefix, int[] ok, List<String> refused) throws Exception {
        Setting sel = settings.get(selectorKey);
        for (java.util.Iterator<String> it = points.keys(); it.hasNext(); ) {
            String opt = it.next();
            if (TvClient.errorOf(tv.call(sel.method, new JSONObject().put(sel.param, opt))) != null) {
                refused.add(prefix + opt);
                continue;
            }
            JSONObject rgb = points.getJSONObject(opt);
            for (java.util.Iterator<String> k = rgb.keys(); k.hasNext(); ) {
                Setting st = settings.get(k.next());
                tally(TvClient.errorOf(tv.call(st.method, new JSONObject().put(st.param, rgb.get(st.key)))),
                        prefix + opt + " " + st.label, ok, refused);
            }
        }
    }

    // ---- small view helpers -----------------------------------------------------------------

    LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
    }

    TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    EditText edit(String s, int type) {
        EditText e = new EditText(this);
        e.setText(s);
        e.setInputType(type);
        e.setTextColor(FG);
        e.setSingleLine(true);
        return e;
    }

    Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    @Override
    protected void onDestroy() {
        exec.shutdownNow();
        super.onDestroy();
    }
}
