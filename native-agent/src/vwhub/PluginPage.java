package vwhub;

import de.vw.mib.configuration.SkinInformationReceiver;
import de.vw.mib.configuration.SkinInformationService;
import de.vw.mib.event.TouchEvent;
import de.vw.mib.graphics.Color;
import de.vw.mib.graphics.Color4b;
import de.vw.mib.graphics.Graphics3D;
import de.vw.mib.graphics.Rectangle;
import de.vw.mib.graphics.drawable.DrawableManager;
import de.vw.mib.graphics.drawable.shape.EllipseDrawable;
import de.vw.mib.graphics.drawable.shape.RectangleDrawable;
import de.vw.mib.graphics.font.FontAttribs;
import de.vw.mib.widgets.AbstractWidget;
import de.vw.mib.widgets.Button;
import de.vw.mib.widgets.Container;
import de.vw.mib.widgets.TextArea;
import de.vw.mib.widgets.View;
import de.vw.mib.widgets.WindowWidget;
import de.vw.mib.widgets.controller.DefaultPushButtonController;
import de.vw.mib.widgets.controller.DefaultViewController;
import de.vw.mib.widgets.controller.WidgetController;
import de.vw.mib.widgets.event.OutEventAdapter;
import de.vw.mib.widgets.event.OutEventListener;
import de.vw.mib.widgets.models.WidgetModel;
import de.vw.mib.widgets.params.ButtonParams;
import de.vw.mib.widgets.params.TextAreaParams;
import de.vw.mib.widgets.params.ViewParams;
import de.vw.mib.widgets.params.WidgetParams;
import de.vw.mib.widgets.ui.ButtonUI;
import de.vw.mib.widgets.ui.TextAreaUI;
import de.vw.mib.widgets.ui.ViewUI;
import de.vw.mib.widgets.ui.WidgetUI;
import de.vw.mib.widgets.internal.ServiceManager;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 应用网格里的「VW HUB」原生页面：把车机本地网页管理端（lamp-panel，127.0.0.1:8080）的功能搬进车机——
 * 车辆状态（电量 / 充电功率 / 续航 / 总里程 / 方位）、极智灯光提醒（灯带亮度、超速门槛）、白框修复扫描间隔、
 * 功能插件开关与全部暂停。管理服务不可达时（如虚拟机里）用内置演示数据。
 */
final class PluginPage {
    private static final String FONT = "VWTextCarUI-Regular.ttf";
    private static final String FONT_BOLD = "VWTextCarUI-Bold.ttf";
    private static final String FONT_HEAD = "VWHeadCarUI-Regular.ttf";
    private static final String BASE = "http://127.0.0.1:8080";
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "PluginPageTimer");
        t.setDaemon(true);
        return t;
    });

    private final Container host;
    private final View view;
    private View dockHome;
    private final int W;
    private final int H;
    private final int baseX;
    private final int baseY;
    private final List<WidgetModel> children = new ArrayList<>();
    private boolean attached;
    private static final int TAB_CAR = 0, TAB_LIGHT = 1, TAB_PLUGINS = 2;
    private int tab = TAB_CAR;

    
    // 功能插件（从网页端 functions 同步；白框改由 CarLife 全屏方案处理，不再在 VW HUB 里展示 borderfix）
    private final List<String> ids = new ArrayList<>(Arrays.asList("smartlight", "speedwarn"));
    private final List<String> names = new ArrayList<>(Arrays.asList("极智灯光 导航联动", "极智灯光 超速提醒"));
    private final List<String> notes = new ArrayList<>(Arrays.asList(
            "通过 SmartLight 把 CarPlay / CarLife 导航的转向提示投到灯带上",
            "超过限速约 8% 时灯带闪黄橙脉冲；只对限速达到门槛的路段提醒"));
    private final List<Boolean> ons = new ArrayList<>(Arrays.asList(false, false));
    private final List<Boolean> pausables = new ArrayList<>(Arrays.asList(true, true));

    // 白框修复扫描间隔：/api/scanms（scan.ms，默认 100ms）
    private static final int[] SCAN_OPTIONS = { 150, 200, 300, 500 };
    private int scanMs = 300;
    private boolean scanOk, scanKnown;

    // 极智灯光：灯带亮度 /api/brightness（30–100）与超速门槛 /api/minlimit
    private static final int[] BRIGHT_OPTIONS = { 30, 50, 70, 100 };
    private static final String[] LIMIT_OPTIONS = { "不限", "40", "50", "60", "70", "80", "90", "100", "110", "120" };
    private int brightness = 50;
    private String minLimit = "60";
    private boolean lightKnown;

    // 车辆状态：/api/charging、/api/vehicle（未取到数据前保持空值，避免显示不准确的演示初始值）
    private boolean chgOk = true;
    private boolean carKnown;
    private Double soc = null;
    private Double power = null;
    private String unit = "kW";
    private String chgState = "";
    private boolean plugged = false;
    private String ac = "", dc = "";
    private Double range = null;
    private Double odo = null;
    private Double heading = null;

    private String version = "";
    private boolean serviceOk;
    private boolean live = true;   // 真机取到管理服务后为 true；取不到则一直用演示数据
    private String lastSig = "";
    private volatile long lastBuildAt;

// 配色：对齐原车 ID.3 / MIB3 暗色主界面 —— 纯黑底、#1A1A1A 圆角卡片、#282828 次级色块、VW 信号黄 #FCBC00
    private Color bg() { return color(0, 0, 0); }
    private Color card() { return color(26, 26, 26); }
    private Color tile() { return color(40, 40, 40); }
    private Color tileHi() { return color(54, 54, 56); }
    private Color divider() { return color(42, 42, 44); }
    private Color fg() { return color(245, 245, 247); }
    private Color muted() { return color(176, 176, 181); }
    private Color muted2() { return color(126, 126, 131); }
    private static final int FALLBACK_ACCENT = 0xFCBC00;
    private int accentRgb = FALLBACK_ACCENT;
    private SkinInformationReceiver themeReceiver;

    private Color accent() { return color((accentRgb >> 16) & 255, (accentRgb >> 8) & 255, accentRgb & 255); }
    private Color accentFg() {
        // 跟随主题色后按亮度自动选深/浅前景，保证按钮文字可读
        double lum = 0.299 * ((accentRgb >> 16) & 255) + 0.587 * ((accentRgb >> 8) & 255) + 0.114 * (accentRgb & 255);
        return lum > 150 ? color(16, 16, 16) : color(250, 250, 250);
    }

    /** 主题强调色跟随车机氛围灯 / HMI 颜色；取不到或未开启时退回大众信号黄。 */
    private boolean refreshAccent() {
        try {
            SkinInformationService sis = ServiceManager.skinInformationService;
            if (sis == null) return false;
            boolean enabled = sis.isAmbientColorEnabled();
            int ambient = sis.getAmbientColor() & 0xFFFFFF;
            int rgb = FALLBACK_ACCENT;
            if (enabled && ambient != 0 && ambient != 0xFFFFFF) {
                // 稍微保证饱和度和亮度，避免淡色在纯黑底上发灰、深色配黑字看不清
                rgb = normalizeAccent(ambient);
            }
            if (rgb != accentRgb) {
                VwhubAgent.log("THEME_ACCENT enabled=" + enabled + " ambient=" + String.format("%06X", ambient)
                        + " -> " + String.format("%06X", rgb));
                accentRgb = rgb;
                return true;
            }
        } catch (Throwable error) {
            VwhubAgent.log("THEME_ACCENT_ERROR " + error);
        }
        return false;
    }

    private static int normalizeAccent(int rgb) {
        float r = ((rgb >> 16) & 255) / 255f, g = ((rgb >> 8) & 255) / 255f, b = (rgb & 255) / 255f;
        float max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
        float v = max, s = max <= 0 ? 0 : (max - min) / max, h;
        if (max == min) return FALLBACK_ACCENT;
        if (max == r) h = ((g - b) / (max - min)) / 6f;
        else if (max == g) h = (2 + (b - r) / (max - min)) / 6f;
        else h = (4 + (r - g) / (max - min)) / 6f;
        if (h < 0) h += 1;
        s = Math.max(s, 0.55f);
        v = Math.max(v, 0.86f);
        float i = (float) Math.floor(h * 6), f = h * 6 - i;
        float p = v * (1 - s), q = v * (1 - f * s), t = v * (1 - (1 - f) * s);
        float nr, ng, nb;
        switch ((int) i % 6) {
            case 0: nr = v; ng = t; nb = p; break;
            case 1: nr = q; ng = v; nb = p; break;
            case 2: nr = p; ng = v; nb = t; break;
            case 3: nr = p; ng = q; nb = v; break;
            case 4: nr = t; ng = p; nb = v; break;
            default: nr = v; ng = p; nb = q; break;
        }
        return (Math.round(nr * 255) << 16) | (Math.round(ng * 255) << 8) | Math.round(nb * 255);
    }

    private void initTheme() {
        try {
            refreshAccent();
            SkinInformationService sis = ServiceManager.skinInformationService;
            if (sis == null || themeReceiver != null) return;
            themeReceiver = new SkinInformationReceiver() {
                public void receiveCurrentSkinMode(int mode) { onThemeChanged(); }
                public void receiveAmbientColorEnabled(boolean enabled) { onThemeChanged(); }
                public void receiveAmbientColor(int color) { onThemeChanged(); }
                public void receiveAmbientHmiAndSrgbColor(String hmi, String srgb) { onThemeChanged(); }
            };
            sis.addSkinInformationReceiver(themeReceiver);
        } catch (Throwable error) {
            VwhubAgent.log("THEME_INIT_ERROR " + error);
        }
    }

    private void onThemeChanged() {
        VwhubAgent.later(() -> {
            try {
                if (refreshAccent()) build();
            } catch (Throwable error) {
                VwhubAgent.log("THEME_REBUILD_ERROR " + error);
            }
        });
    }
    private Color green() { return color(88, 210, 124); }
    private Color yellow() { return color(245, 196, 60); }
    private Color red() { return color(235, 80, 72); }
    private Color track() { return color(52, 52, 55); }
    private Color pink() { return color(240, 92, 142); }

    private PluginPage(Container stage) {
        this.host = (Container) stage.getScreen();
        this.W = Math.max(1, stage.get_width());
        this.H = Math.max(1, stage.get_height());
        int baseX0 = stage.getAbsX() - host.getAbsX();
        int baseY0 = stage.getAbsY() - host.getAbsY();
        this.baseX = baseX0;
        this.baseY = baseY0;
        int baseX = baseX0;
        int baseY = baseY0;
        ViewParams params = geometry(new ViewParams(), baseX, baseY, W, H);
        params.colorBackground = bg();
        params.backgroundType = 1;
        params.opaque = true;
        params.covering = true;
        params.touchForwardingMode = 0;
        this.view = new View();
        this.view.init((WidgetParams) params, "PluginManager.View", -1);
        this.view.setUI((WidgetUI) new ViewUI());
        this.view.setController((WidgetController) new DefaultViewController() {
            public boolean consumeTouchEvent(TouchEvent touchEvent) {
                int type = touchEvent.getType();
                if (type == TouchEvent.PRESS || type == TouchEvent.RELEASE)
                    VwhubAgent.log("P_TOUCH type=" + type + " x=" + touchEvent.getX() + " y=" + touchEvent.getY());
                boolean childConsumed = super.consumeTouchEvent(touchEvent);
                // 顶部短横属于系统通知抽屉：这一区域没有点到本页控件时不要抢占触摸，
                // 否则会打断 SYSTEM_CONTROLCENTER_MAIN 的下拉并发手势。
                if (!childConsumed && type == TouchEvent.PRESS
                        && touchEvent.getY() <= 70
                        && touchEvent.getX() >= 650 && touchEvent.getX() <= 1150) {
                    VwhubAgent.log("P_TOUCH_PASS_HANDLE x=" + touchEvent.getX() + " y=" + touchEvent.getY());
                    return false;
                }
                return view.is_activated();
            }
        });
        initTheme();
        VwhubAgent.log("PLUGIN_PAGE_INIT w=" + W + " h=" + H);
    }

    // ---------- 数据读取（后台线程，回来后切回 HMI 线程重建界面）----------

    private void refreshState() {
        // 首轮稍等，避免刚打开页面就和首屏渲染抢 UI 线程；之后低频刷新
        TIMER.scheduleWithFixedDelay(this::pollOnce, 1500, 10000, TimeUnit.MILLISECONDS);
    }

    private void pollOnce() {
        try {
            if (refreshAccent()) {
                VwhubAgent.later(this::build);
            }
        } catch (Throwable ignored) {}
        if (!attached || !live) return;
        try {
            if (!serviceOk) {
                String st = httpGet(BASE + "/api/state");
                parseState(st);
                serviceOk = true;
            }
            try {
                String ver = httpGet(BASE + "/api/version");
                String v = str(ver, "version");
                if (v != null) version = v;
            } catch (Throwable ignored) {}
            try {
                parseCharging(httpGet(BASE + "/api/charging"));
            } catch (Throwable ignored) {}
            try {
                parseVehicle(httpGet(BASE + "/api/vehicle"));
            } catch (Throwable ignored) {}
            try {
                String b = httpGet(BASE + "/api/brightness");
                Double v = num(b, "value");
                if (v != null && v > 0) { brightness = (int) Math.round(v); lightKnown = true; }
            } catch (Throwable ignored) {}
            try {
                String m = httpGet(BASE + "/api/minlimit");
                String v = str(m, "value");
                if (v != null && !v.isEmpty()) { minLimit = v; lightKnown = true; }
            } catch (Throwable ignored) {}
            try {
                String sc = httpGet(BASE + "/api/scanms");
                Double ms = num(sc, "ms");
                if (ms != null) {
                    scanMs = ms.intValue();
                    Boolean ok = bool(sc, "ok");
                    scanOk = ok != null && ok;
                    scanKnown = true;
                }
            } catch (Throwable ignored) {}
            String sig = signature();
            long sinceBuildMs = (System.nanoTime() - lastBuildAt) / 1_000_000L;
            if (!sig.equals(lastSig) && sinceBuildMs > 1000) {
                lastSig = sig;
                VwhubAgent.later(() -> { if (attached) build(); });
            }
        } catch (Throwable error) {
            // 管理服务不在（虚拟机）：用演示数据，不再反复尝试
            live = false;
        }
    }

    private String signature() {
        return carKnown + "|" + soc + "|" + power + "|" + chgState + "|" + plugged + "|" + ac + "|" + dc + "|" + chgOk
                + "|" + range + "|" + odo + "|" + heading + "|" + brightness + "|" + minLimit + "|" + scanMs
                + "|" + scanOk + "|" + ons + "|" + pausables + "|" + version;
    }

    private void toggle(int index) {
        final String id = ids.get(index);
        final boolean target = !ons.get(index);
        ons.set(index, target);
        build();
        lastSig = signature();
        if (!live) return;
        TIMER.execute(() -> {
            try {
                httpPost(BASE + "/api/toggle?id=" + URLEncoder.encode(id, "UTF-8") + "&action=" + (target ? "on" : "off"));
                fetchAll();
            } catch (Throwable error) {
                VwhubAgent.log("PLUGIN_TOGGLE_ERROR " + error);
            }
        });
    }

    private void toggleAll() {
        boolean pausing = false;
        for (int i = 0; i < ids.size(); i++) if (ons.get(i) && pausables.get(i)) pausing = true;
        final boolean doPause = pausing;
        for (int i = 0; i < ids.size(); i++) {
            if (doPause) { if (ons.get(i) && pausables.get(i)) ons.set(i, false); }
            else if (!ons.get(i)) ons.set(i, true);
        }
        build();
        lastSig = signature();
        if (!live) return;
        TIMER.execute(() -> {
            try {
                for (int i = 0; i < ids.size(); i++) {
                    boolean wasOn = !ons.get(i);
                    if (doPause && wasOn && pausables.get(i)) {
                        httpPost(BASE + "/api/toggle?id=" + URLEncoder.encode(ids.get(i), "UTF-8") + "&action=pause");
                    } else if (!doPause && ons.get(i)) {
                        httpPost(BASE + "/api/toggle?id=" + URLEncoder.encode(ids.get(i), "UTF-8") + "&action=on");
                    }
                }
                fetchAll();
            } catch (Throwable error) {
                VwhubAgent.log("PLUGIN_BULK_ERROR " + error);
            }
        });
    }

    private void fetchAll() {
        try {
            parseState(httpGet(BASE + "/api/state"));
            String sig = signature();
            if (!sig.equals(lastSig)) {
                lastSig = sig;
                VwhubAgent.later(() -> { if (attached) build(); });
            }
        } catch (Throwable ignored) {}
    }

    private void setScan(final int ms) {
        scanMs = ms; scanOk = true; scanKnown = true;
        build();
        lastSig = signature();
        if (!live) return;
        TIMER.execute(() -> {
            try {
                httpPost(BASE + "/api/scanms?v=" + ms);
                fetchAll();
            } catch (Throwable error) {
                VwhubAgent.log("PLUGIN_SCANMS_ERROR " + error);
            }
        });
    }

    private void setBrightness(final int v) {
        brightness = v; lightKnown = true;
        build();
        lastSig = signature();
        if (!live) return;
        TIMER.execute(() -> {
            try {
                httpPost(BASE + "/api/brightness?v=" + v);
                fetchAll();
            } catch (Throwable error) {
                VwhubAgent.log("PLUGIN_BRIGHTNESS_ERROR " + error);
            }
        });
    }

    private void setMinLimit(final String v) {
        minLimit = v; lightKnown = true;
        build();
        lastSig = signature();
        if (!live) return;
        TIMER.execute(() -> {
            try {
                httpPost(BASE + "/api/minlimit?v=" + URLEncoder.encode(v, "UTF-8"));
                fetchAll();
            } catch (Throwable error) {
                VwhubAgent.log("PLUGIN_MINLIMIT_ERROR " + error);
            }
        });
    }

    private void parseState(String body) {
        if (body == null) return;
        List<String> pIds = new ArrayList<>();
        List<String> pNames = new ArrayList<>();
        List<String> pNotes = new ArrayList<>();
        List<Boolean> pOns = new ArrayList<>();
        List<Boolean> pPaus = new ArrayList<>();
        int i = 0;
        while (true) {
            int s = body.indexOf('{', i);
            if (s < 0) break;
            int e = body.indexOf('}', s);
            if (e < 0) break;
            String obj = body.substring(s, e + 1);
            String id = str(obj, "id"), name = str(obj, "name"), note = str(obj, "note");
            Boolean on = bool(obj, "on"), pausable = bool(obj, "pausable");
            if (id != null && name != null && on != null && !"borderfix".equals(id)) {
                pIds.add(id); pNames.add(name); pNotes.add(note == null ? "" : note); pOns.add(on);
                pPaus.add(pausable == null || pausable);
            }
            i = e + 1;
        }
        if (pIds.isEmpty()) return;
        synchronized (this) {
            ids.clear(); ids.addAll(pIds);
            names.clear(); names.addAll(pNames);
            notes.clear(); notes.addAll(pNotes);
            ons.clear(); ons.addAll(pOns);
            pausables.clear(); pausables.addAll(pPaus);
        }
    }

    private void parseCharging(String body) {
        if (body == null) return;
        Boolean ok = bool(body, "ok");
        if (ok != null) chgOk = ok;
        Double s = num(body, "soc"); if (s != null) soc = s;
        Double p = num(body, "power"); if (p != null) power = p;
        String u = str(body, "unit"); if (u != null && !u.isEmpty()) unit = u;
        String st = str(body, "state"); if (st != null) chgState = st;
        Boolean pl = bool(body, "plugged"); if (pl != null) plugged = pl;
        String a = str(body, "ac"); if (a != null) ac = a;
        String d = str(body, "dc"); if (d != null) dc = d;
        if (ok != null || s != null || p != null || st != null) carKnown = true;
    }

    private void parseVehicle(String body) {
        if (body == null) return;
        Double r = num(body, "range"); if (r != null) range = r;
        Double o = num(body, "odo"); if (o != null) odo = o;
        Double h = num(body, "heading"); if (h != null) heading = h;
    }

    private static String str(String obj, String key) {
        String k = "\"" + key + "\":\"";
        int i = obj.indexOf(k);
        if (i < 0) return null;
        int s = i + k.length();
        StringBuilder sb = new StringBuilder();
        while (s < obj.length()) {
            char c = obj.charAt(s++);
            if (c == '\\' && s < obj.length()) {
                char n = obj.charAt(s++);
                if (n == 'n') sb.append('\n');
                else if (n == 'u' && s + 4 <= obj.length()) {
                    try { sb.append((char) Integer.parseInt(obj.substring(s, s + 4), 16)); } catch (Exception ignored) {}
                    s += 4;
                } else sb.append(n);
            } else if (c == '"') break;
            else sb.append(c);
        }
        return sb.toString();
    }

    private static Boolean bool(String obj, String key) {
        String k = "\"" + key + "\":";
        int i = obj.indexOf(k);
        if (i < 0) return null;
        int s = i + k.length();
        if (obj.startsWith("true", s)) return Boolean.TRUE;
        if (obj.startsWith("false", s)) return Boolean.FALSE;
        return null;
    }

    private static Double num(String obj, String key) {
        String k = "\"" + key + "\":";
        int i = obj.indexOf(k);
        if (i < 0) return null;
        int s = i + k.length();
        while (s < obj.length() && obj.charAt(s) == ' ') s++;
        if (s >= obj.length()) return null;
        char c = obj.charAt(s);
        if (c == '"') {
            int e = obj.indexOf('"', s + 1);
            if (e < 0) return null;
            try { return Double.parseDouble(obj.substring(s + 1, e)); } catch (Exception ex) { return null; }
        }
        if (c != '-' && (c < '0' || c > '9')) return null;
        int e = s;
        while (e < obj.length() && "-+.eE0123456789".indexOf(obj.charAt(e)) >= 0) e++;
        try { return Double.parseDouble(obj.substring(s, e)); } catch (Exception ex) { return null; }
    }

    private static String httpGet(String url) throws Exception { return http(url, "GET"); }

    private static String httpPost(String url) throws Exception { return http(url, "POST"); }

    private static String http(String url, String method) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(1200);
        conn.setReadTimeout(2500);
        conn.setRequestMethod(method);
        try {
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    // ---------- 界面 ----------

// ===== 形状图层：圆角卡片 / 圆形 / 强调色块统一由自绘 UI 绘制 =====

    private static final class Shape {
        final int kind; // 0 = 圆角矩形, 1 = 圆
        final int x, y, w, h, r, cr, cg, cb;
        Shape(int kind, int x, int y, int w, int h, int r, Color c) {
            this.kind = kind; this.x = x; this.y = y; this.w = w; this.h = h; this.r = r;
            this.cr = Math.max(0, Math.min(255, c.getDayColor().getRed()));
            this.cg = Math.max(0, Math.min(255, c.getDayColor().getGreen()));
            this.cb = Math.max(0, Math.min(255, c.getDayColor().getBlue()));
        }
    }

    private static final class ShapeLayerUI implements WidgetUI {
        private final List<Shape> shapes;
        private WidgetModel widget;
        private RectangleDrawable rect;
        private RoundRectCache roundCache;

        ShapeLayerUI(List<Shape> shapes) { this.shapes = shapes; }

        public void init() {}
        public void deInit() {
            try { if (rect != null) rect.dispose(); } catch (Throwable ignored) {}
            if (roundCache != null) roundCache.clear();
            rect = null;
            roundCache = null;
        }
        public WidgetModel getWidget() { return widget; }
        public void setWidget(WidgetModel widget) { this.widget = widget; }

        private void fill(int x, int y, int w, int h, Color4b col) throws Exception {
            if (w <= 0 || h <= 0) return;
            if (rect == null) rect = lastManager.createRectangleDrawable();
            rect.setColor(col);
            rect.set(x, y, w, h);
            rect.draw();
        }
        private DrawableManager lastManager;

        public void paint(Graphics3D g3d, de.vw.mib.widgets.models.ViewModel viewModel, WidgetModel w,
                          Rectangle clip, Rectangle bounds, boolean enabled, float alpha, int mode) {
            if (shapes.isEmpty()) return;
            long p0 = System.nanoTime();
            int calls = 0;
            int ox = 0, oy = 0; // Graphics3D 已以页面原点为坐标系，直接按页面内坐标绘制
            DrawableManager dm = g3d.getDrawableManager();
            lastManager = dm;
            try { g3d.setBlendingEnabled(true); } catch (Throwable ignored) {}
            for (Shape s : shapes) {
                try {
                    Color4b col = new Color4b(s.cr, s.cg, s.cb, 255);
                    int x = ox + s.x, y = oy + s.y, sw = s.w, sh = s.h;
                    if (s.kind == 0) {
                        // 卡片/按钮用抗锯齿圆角纹理（单次 draw call），半径封顶 18px，贴近原车 HMI 的细腻小圆角
                        int rad = Math.min(s.r, 18);
                        if (rad <= 0 || sw < 4 || sh < 4) { fill(x, y, sw, sh, col); calls++; continue; }
                        if (roundCache == null) roundCache = new RoundRectCache();
                        roundCache.draw(dm, x, y, sw, sh, rad, s.cr, s.cg, s.cb);
                        calls++;
                        continue;
                    }
                    int r = Math.min(sw, sh) / 2;
                    if (r <= 0 || sw < 4 || sh < 4) { fill(x, y, sw, sh, col); calls++; continue; }
                    // 圆形（状态点/圆钮）同样走圆角纹理，天然抗锯齿
                    if (roundCache == null) roundCache = new RoundRectCache();
                    roundCache.draw(dm, x, y, sw, sh, r, s.cr, s.cg, s.cb);
                    calls++;
                } catch (Throwable ignored) {}
            }
            long ms = (System.nanoTime() - p0) / 1_000_000L;
            VwhubAgent.log("PLUGIN_PAINT_MS shapes=" + shapes.size() + " calls=" + calls + " ms=" + ms);
        }
    }

    private final List<Shape> shapes = new ArrayList<>();

    private void addRR(int x, int y, int w, int h, int r, Color c) { shapes.add(new Shape(0, x, y, w, h, r, c)); }
    private void addCircle(int cx, int cy, int radius, Color c) { shapes.add(new Shape(1, cx - radius, cy - radius, radius * 2, radius * 2, 0, c)); }

    private void addShapeLayer() {
        TextAreaParams params = geometry(new TextAreaParams(), 0, 0, W, H);
        params.font = new FontAttribs(FONT, 14);
        params.colorBackground = new Color(new Color4b(0, 0, 0, 0));
        params.colorForeground = new Color(new Color4b(0, 0, 0, 0));
        params.text = "";
        params.visualLineCount = 1;
        TextArea area = new TextArea();
        area.init((WidgetParams) params, "PluginManager.Shapes", -1);
        area.setUI((WidgetUI) new ShapeLayerUI(shapes));
        children.add((WidgetModel) area);
    }

    // ===== 页面骨架 =====

    private void build() {
        long t0 = System.nanoTime();
        synchronized (this) {
            children.clear();
            shapes.clear();
            addRR(0, 0, W, H, 0, bg());

            // 形状图层先入树、文字与按钮叠在其上
            addShapeLayer();

            // 页头：标题 + 副标题 + 三页签（车辆 / 灯光 / 插件）+ 右上关闭
            label("Title", "VW HUB", 44, 18, 296, 62, 44, fg(), 0, 1, FONT_HEAD);

            // 显式「返回应用列表」按钮：全屏覆盖层下系统 8 点主菜单图标无法置顶，给页面内可见入口
            int headY = 22, headH = 60;
            addRR(350, headY, 210, headH, headH / 2, tile());
            addClickable("PluginManager.BackHome", "返回应用列表", 350, headY, 210, headH, 26, fg(), 1, this::close);

            int closeW = 112;
            int closeX = W - 44 - closeW;
            addRR(closeX, headY, closeW, headH, headH / 2, card());
            addClickable("PluginManager.Close", "退出", closeX, headY, closeW, headH, 28, fg(), 1, this::close);

            int tabW = 156, tabH = 60, tabGap = 12, tabY = headY;
            int tabsStart = closeX - 24 - (tabW * 3 + tabGap * 2);
            drawTabPill("TabCar", "车辆", tabsStart, tabY, tabW, tabH, tab == TAB_CAR, () -> selectTab(TAB_CAR));
            drawTabPill("TabLight", "灯带设置", tabsStart + tabW + tabGap, tabY, tabW, tabH, tab == TAB_LIGHT, () -> selectTab(TAB_LIGHT));
            drawTabPill("TabPlug", "插件", tabsStart + (tabW + tabGap) * 2, tabY, tabW, tabH, tab == TAB_PLUGINS, () -> selectTab(TAB_PLUGINS));

            if (tab == TAB_CAR) buildCarTab();
            else if (tab == TAB_LIGHT) buildLightTab();
            else buildPluginsTab();

            // 页脚状态
            int footY = H - 38;
            if (serviceOk) {
                addCircle(46, footY + 18, 5, green());
                label("Foot", "已连接车机服务" + (version.isEmpty() ? "" : " · v" + version), 58, footY, W - 104, 36, 24, muted2(), 0);
            } else {
                addCircle(46, footY + 18, 5, muted2());
                label("Foot", "演示数据 · 未连接车机服务 127.0.0.1:8080", 58, footY, W - 104, 36, 24, muted2(), 0);
            }

            long t1 = System.nanoTime();
            view.setChildren(children.toArray(new WidgetModel[0]));
            long t2 = System.nanoTime();
            if (view.is_activated()) {
                for (WidgetModel c : children) {
                    try {
                        if (c.getView() == null && c instanceof AbstractWidget) ((AbstractWidget) c).setView(view);
                        WidgetController ctl = c.getController();
                        if (ctl != null) ctl.init();
                        c.activate();
                    } catch (Throwable error) {
                        VwhubAgent.log("PLUGIN_ACTIVATE_ERROR " + error);
                    }
                }
            }
            long t3 = System.nanoTime();
            view.invalidate();
            view.repaint();
            long t4 = System.nanoTime();
            lastBuildAt = t4;
            VwhubAgent.log("PLUGIN_BUILD_MS tab=" + tab + " n=" + children.size()
                    + " create=" + (t1 - t0) / 1_000_000L + " set=" + (t2 - t1) / 1_000_000L
                    + " act=" + (t3 - t2) / 1_000_000L + " inv=" + (t4 - t3) / 1_000_000L
                    + " total=" + (t4 - t0) / 1_000_000L);
        }
    }

    private void selectTab(int next) {
        if (tab == next) return;
        tab = next;
        build();
        lastSig = signature();
    }

    private void drawTabPill(String id, String caption, int x, int y, int w, int h, boolean selected, Runnable action) {
        addRR(x, y, w, h, h / 2, selected ? accent() : card());
        addClickable("PluginManager." + id, caption, x, y, w, h, 28, selected ? accentFg() : muted(), 1, action, selected ? FONT_BOLD : FONT);
    }

    // ===== 页一：车辆（大卡片 + 三小格，对齐原厂主屏卡片布局）=====

    private void buildCarTab() {
        int x0 = 44, y0 = 112, x1 = W - 44, y1 = H - 46;
        int cw = x1 - x0, ch = y1 - y0;
        int gap = 18;
        int topH = Math.round(ch * 0.57f);
        int botY = y0 + topH + gap;
        int botH = y1 - botY;

        // --- 左大卡：电池电量 ---
        int lw = Math.round((cw - gap) * 0.49f);
        int lx = x0, ly = y0, lh = topH;
        addRR(lx, ly, lw, lh, 28, card());
        label("CarHead", "动力电池当前电量", lx + 34, ly + 18, lw - 68, 50, 36, fg(), 0);
        boolean charging = "charging".equals(chgState) && power != null && power > 0.1;
        if (charging) label("SocState", "正在充电", lx + 34, ly + 68, lw - 68, 36, 28, green(), 0);
        else if (!carKnown) label("SocState", "读取中…", lx + 34, ly + 68, lw - 68, 36, 28, muted(), 0);
        String socTxt = soc == null ? "--" : formatSoc(soc) + "%";
        Color socColor = fg();
        if (soc != null) {
            if (soc < 10) socColor = red();
            else if (soc < 20) socColor = yellow();
        }
        label("SocVal", socTxt, lx + 30, ly + 100, lw - 60, 124, 104, socColor, 0, 1, FONT_BOLD);
        int bx = lx + 34, by = ly + lh - 58, bw = lw - 68, bh = 20;
        addRR(bx, by, bw, bh, bh / 2, track());
        double socPct = soc == null ? 0 : Math.max(0, Math.min(100, soc));
        int fill = (int) Math.round(bw * socPct / 100.0);
        if (fill > 8) addRR(bx, by, fill, bh, bh / 2, charging ? green() : accent());
        else if (fill > 0) addRR(bx, by, Math.max(fill, bh), bh, bh / 2, charging ? green() : accent());

        // --- 右大卡：充电状态 / 功率 ---
        int rx = x0 + lw + gap, rw = x1 - rx, ry = y0, rh = topH;
        addRR(rx, ry, rw, rh, 28, card());
        label("ChgHead", "充电功率", rx + 34, ry + 18, rw - 68, 50, 36, fg(), 0);
        String kind = "connected".equals(dc) ? "直流快充" : ("connected".equals(ac) ? "交流慢充" : "");
        String st;
        boolean stGreen = false;
        if (!carKnown) st = "读取中…";
        else if (!chgOk) st = "充电服务未响应";
        else if (charging) {
            st = (kind.isEmpty() ? "" : kind + " · ") + "已插枪 · 正在充电";
            stGreen = true;
        } else if ("chargingFinished".equals(chgState)) {
            st = plugged ? "已插枪 · 已充满" : "已充满";
            stGreen = plugged;
        } else if (plugged) {
            st = (kind.isEmpty() ? "" : kind + " · ") + "已插枪 · 未充电";
            stGreen = true;
        } else st = "未插枪";
        String pwTxt = (power == null ? "-- kW" : String.format("%.1f kW", power));
        label("PwrVal", pwTxt, rx + 30, ry + 70, rw - 60, 124, 104, charging ? fg() : muted(), 0, 1, FONT_BOLD);
        Color stColor = stGreen ? green() : muted();
        addRR(rx + 34, ry + rh - 57, 14, 14, 7, stColor);
        label("ChgState", st, rx + 58, ry + rh - 70, rw - 90, 36, 28, stColor, 0);

        // --- 下排三小格：续航 / 总里程 / 方位 ---
        int tileW = (cw - gap * 2) / 3;
        String[] caps = { "剩余续航", "总里程", "行驶方向" };
        String[] vals = {
                (range == null ? "—" : trim(range)) + " km",
                (odo == null ? "—" : String.format("%,d", Math.round(odo))) + " km",
                heading == null ? "—" : headingWord(heading)
        };
        for (int i = 0; i < 3; i++) {
            int tx = x0 + i * (tileW + gap);
            addRR(tx, botY, tileW, botH, 26, tile());
            label("StatC" + i, caps[i], tx + 30, botY + 22, tileW - 60, 46, 34, fg(), 0);
            if (i == 2 && heading != null) {
                // 行驶方向：文字后面紧跟角度数字，水平并排，避免角度单独掉到下一行显得松散
                String word = vals[2];
                int dirFont = word.length() >= 4 ? 58 : 68;
                int wordW = word.length() * dirFont;
                label("StatV2", word, tx + 28, botY + 84, wordW + 8, 96, dirFont, fg(), 0, 1, FONT_BOLD);
                label("StatDeg", Math.round(heading) + "°", tx + 28 + wordW + 14, botY + 108, 104, 48, 34, muted(), 0);
            } else {
                label("StatV" + i, vals[i], tx + 28, botY + 84, tileW - 46, 96, 68, fg(), 0, 1, FONT_BOLD);
            }
        }
    }

    // ===== 页二：灯光（左侧说明 + 右侧亮度 / 门槛）=====

    private void buildLightTab() {
        int x0 = 44, y0 = 112, x1 = W - 44, y1 = H - 46;
        int cw = x1 - x0, ch = y1 - y0;
        int gap = 18;
        int leftW = 360;
        int lx = x0, ly = y0, lh = ch;
        addRR(lx, ly, leftW, lh, 28, card());

        // 图标块 + 标题 + 说明
        addRR(lx + 32, ly + 34, 92, 92, 24, accent());
        // 图标：三根由低到高的亮度条
        int barBase = ly + 34 + 70;
        addRR(lx + 32 + 21, barBase - 24, 10, 24, 0, accentFg());
        addRR(lx + 32 + 41, barBase - 40, 10, 40, 0, accentFg());
        addRR(lx + 32 + 61, barBase - 58, 10, 58, 0, accentFg());
        label("LightTitle", "极智灯光", lx + 32, ly + 150, leftW - 64, 46, 36, fg(), 0, 1, FONT_BOLD);
        String[] desc = { "随导航转向与超速风险联动", "把提示投到车内灯带", "", "· 转向提示随导航亮起", "· 超速时黄橙脉冲闪动", "· 亮度与限速门槛可调" };
        for (int i = 0; i < desc.length; i++) {
            if (desc[i].isEmpty()) continue;
            label("LightDesc" + i, desc[i], lx + 30, ly + 196 + i * 34, leftW - 60, 36, 26, muted(), 0);
        }

        // 左下角：当前设置摘要（整体略下移，给上方放大的说明文字留出空间）
        int sy = ly + lh - 116;
        addRR(lx + 28, sy - 18, leftW - 56, 1, 0, divider());
        label("CurBrightCap", "当前亮度", lx + 34, sy, 150, 32, 26, muted2(), 0);
        label("CurBrightVal", brightness + " / 100", lx + 34, sy + 40, 150, 44, 34, fg(), 0, 1, FONT_BOLD);
        label("CurLimitCap", "超速门槛", lx + 190, sy, 150, 32, 26, muted2(), 0);
        label("CurLimitVal", "不限".equals(minLimit) ? "不限" : minLimit + " km/h", lx + 190, sy + 40, leftW - 214, 44, 34, fg(), 0, 1, FONT_BOLD);

        // --- 右侧上卡：灯带亮度 ---
        int rx = x0 + leftW + gap, rw = x1 - rx;
        int brightH = 180;
        addRR(rx, y0, rw, brightH, 28, card());
        label("BrightCap", "灯带亮度", rx + 34, y0 + 18, 360, 50, 36, fg(), 0, 1, FONT_BOLD);
        int innerX = rx + 34, innerW = rw - 68, btnGap = 10;
        int ow = (innerW - btnGap * 3) / 4;
        int oh = 64;
        int oy = y0 + 98;
        for (int i = 0; i < BRIGHT_OPTIONS.length; i++) {
            int v = BRIGHT_OPTIONS[i];
            boolean sel = brightness == v;
            int ox = innerX + i * (ow + btnGap);
            addRR(ox, oy, ow, oh, 24, sel ? accent() : tile());
            addClickable("PluginManager.Bright" + v, String.valueOf(v), ox, oy, ow, oh, 30,
                    sel ? accentFg() : fg(), 1, () -> setBrightness(v), sel ? FONT_BOLD : FONT);
        }

        // --- 右侧下卡：超速提醒门槛（步进器 + 常用值直接点选）---
        int limY = y0 + brightH + gap;
        int limH = y1 - limY;
        addRR(rx, limY, rw, limH, 28, card());
        label("LimitCap", "超速提醒门槛", rx + 34, limY + 18, 420, 50, 36, fg(), 0, 1, FONT_BOLD);

        int selIdx = 0;
        for (int i = 0; i < LIMIT_OPTIONS.length; i++) if (LIMIT_OPTIONS[i].equals(minLimit)) { selIdx = i; break; }
        final int curIdx = selIdx;
        int stepD = 84, stepY = limY + 104;
        int leftX = rx + 34, rightX = rx + rw - 34 - stepD;
        // 步进按钮改用与全页一致的单矩形圆角块，避免扫描线圆形的锯齿
        addRR(leftX, stepY, stepD, stepD, 24, tile());
        addClickable("PluginManager.LimitMinus", "−", leftX, stepY, stepD, stepD, 42, fg(), 1, () -> {
            int ni = (curIdx - 1 + LIMIT_OPTIONS.length) % LIMIT_OPTIONS.length;
            String v = LIMIT_OPTIONS[ni];
            setMinLimit("不限".equals(v) ? "0" : v);
        }, FONT);
        addRR(rightX, stepY, stepD, stepD, 24, tile());
        addClickable("PluginManager.LimitPlus", "+", rightX, stepY, stepD, stepD, 42, fg(), 1, () -> {
            int ni = (curIdx + 1) % LIMIT_OPTIONS.length;
            String v = LIMIT_OPTIONS[ni];
            setMinLimit("不限".equals(v) ? "0" : v);
        }, FONT);

        String bigVal = "不限".equals(minLimit) ? "不限" : minLimit;
        label("LimitVal", bigVal, rx + 150, limY + 100, rw - 300, 92, 68, fg(), 1, 1, FONT_BOLD);
        if (!"不限".equals(minLimit)) {
            label("LimitUnit", "km/h", rx + 150, limY + 174, rw - 300, 32, 26, muted2(), 1);
        }

        // 常用档位直接点选（去掉 90/110，减少按钮数量，按钮更大更好点）；其他低档仍可通过 −/+ 步进到
        String[] quick = { "不限", "60", "70", "80", "100", "120" };
        int qPad = 34, qGap = 10;
        int qInnerW = rw - qPad * 2;
        int qW = (qInnerW - qGap * (quick.length - 1)) / quick.length;
        int qH = 64, qY = limY + limH - 122;
        int qStartX = rx + qPad + (qInnerW - (qW * quick.length + qGap * (quick.length - 1))) / 2;
        for (int i = 0; i < quick.length; i++) {
            String v = quick[i];
            boolean sel = "不限".equals(v) ? ("不限".equals(minLimit) || "0".equals(minLimit)) : v.equals(minLimit);
            int qx = qStartX + i * (qW + qGap);
            addRR(qx, qY, qW, qH, 24, sel ? accent() : tile());
            addClickable("PluginManager.LimitQuick" + v, v, qx, qY, qW, qH, 30,
                    sel ? accentFg() : fg(), 1, () -> setMinLimit("不限".equals(v) ? "0" : v), sel ? FONT_BOLD : FONT);
        }
        label("LimitHint", "限速低于门槛的路段不亮灯；“不限”即所有限速都提醒", rx + 34, limY + limH - 50, rw - 68, 36, 25, muted2(), 1);
    }

    // ===== 页三：插件（列表行 + 拨动开关 + 白框扫描间隔）=====

    private void buildPluginsTab() {
        int x0 = 44, x1 = W - 44, cw = x1 - x0;

        label("PlugTitle", "功能插件", x0 + 8, 108, 360, 48, 38, fg(), 0, 1, FONT_BOLD);
        boolean anyPausableOn = false;
        for (int i = 0; i < ids.size(); i++) if (ons.get(i) && pausables.get(i)) anyPausableOn = true;
        int bulkW = 210, bulkH = 60, bulkX = x1 - bulkW;
        addRR(bulkX, 110, bulkW, bulkH, 16, tile());
        addClickable("PluginManager.Bulk", anyPausableOn ? "全部暂停" : "全部启用", bulkX, 110, bulkW, bulkH, 28, fg(), 1, this::toggleAll, FONT);

        // 每个插件一张独立卡片，间距拉开，避免文字、开关、扫描按钮挤在一起
        int count = Math.min(ids.size(), 4);
        int y = 182, gap = 12;
        for (int i = 0; i < count; i++) {
            int rh = "borderfix".equals(ids.get(i)) ? 184 : 120;
            addRR(x0, y, cw, rh, 18, card());
            drawPluginRow(i, x0, y, cw, rh);
            y += rh + gap;
        }
        label("PlugHint", "单个开关为长期设置；「全部暂停」仅临时停用，重启车机后自动恢复", x0 + 8, H - 82, cw - 16, 38, 26, muted2(), 0);
    }

    private void drawPluginRow(final int idx, int px, int y, int cw, int rh) {
        String id = ids.get(idx);
        String name = names.get(idx), note = notes.get(idx);
        boolean on = ons.get(idx);
        boolean border = "borderfix".equals(id);

        // 左侧图标
        String glyph; Color iconBg, iconFg;
        if ("smartlight".equals(id)) { glyph = "灯"; iconBg = color(56, 46, 18); iconFg = accent(); }
        else if ("borderfix".equals(id)) { glyph = "框"; iconBg = color(32, 40, 48); iconFg = color(150, 196, 230); }
        else { glyph = "速"; iconBg = color(52, 30, 40); iconFg = pink(); }
        int iconY = border ? y + 20 : y + (rh - 62) / 2;
        addRR(px + 24, iconY, 62, 62, 16, iconBg);
        label("Icon" + idx, glyph, px + 24, iconY, 62, 62, 32, iconFg, 1, 1, FONT_BOLD);

        // 名称 + 一行完整说明（字号整体放大一档）
        int tx = px + 104, tw = cw - 104 - 184;
        int nameY = border ? y + 12 : y + 14;
        label("Name" + idx, name, tx, nameY, tw, 42, 30, fg(), 0, 1, FONT_BOLD);
        label("Note" + idx, note, tx, nameY + 42, tw, 38, 26, muted(), 0, 1);

        // 右侧文字状态按钮
        int swW = 136, swH = 54, swX = px + cw - 24 - swW;
        int swY = border ? y + 14 : y + (rh - swH) / 2;
        addRR(swX, swY, swW, swH, 16, on ? accent() : color(62, 62, 65));
        addClickable("PluginManager.Toggle" + idx, on ? "已启用" : "已禁用", swX, swY, swW, swH, 26,
                on ? accentFg() : color(200, 200, 205), 1, () -> toggle(idx), on ? FONT_BOLD : FONT);

        if (border) {
            int chipH = 56, chipY = y + 110;
            String cur = scanKnown ? (scanOk ? scanMs + " ms" : "默认 100 ms") : "演示";
            label("ScanLabel", "扫描间隔 · " + cur, tx, chipY + 8, 360, 40, 25, muted(), 0);
            int cx = tx + 320;
            for (int ms : SCAN_OPTIONS) {
                boolean sel = scanKnown && scanMs == ms;
                int cw2 = 136;
                if (cx + cw2 > px + cw - 24) break;
                addRR(cx, chipY, cw2, chipH, 16, sel ? accent() : tile());
                addClickable("PluginManager.Scan" + ms, String.valueOf(ms), cx, chipY, cw2, chipH, 30, sel ? accentFg() : fg(), 1, () -> setScan(ms), sel ? FONT_BOLD : FONT);
                cx += cw2 + 10;
            }
        }
    }

    // ---------- 公共控件 ----------

    private void addClickable(String id, String caption, int x, int y, int w, int h, int size, Color color, int align, Runnable action) {
        addClickable(id, caption, x, y, w, h, size, color, align, action, FONT);
    }

    private void addClickable(String id, String caption, int x, int y, int w, int h, int size, Color color, int align, Runnable action, String font) {
        ButtonParams params = geometry(new ButtonParams(), x, y, w, h);
        params.interactive = true;
        params.eventSender = id;
        params.colorsBackground = colors(color(0, 0, 0), color(0, 0, 0));
        Button button = new Button();
        button.init((WidgetParams) params, id, -1);
        button.setUI((WidgetUI) new ButtonUI());
        DefaultPushButtonController controller = new DefaultPushButtonController();
        button.setController((WidgetController) controller);
        controller.addOutEventListener((OutEventListener) new OutEventAdapter() {
            public void outHMIEventFired(String event) {
                if ("released".equals(event) || event.endsWith(".released")) {
                    long a0 = System.nanoTime();
                    try {
                        action.run();
                    } catch (Throwable error) {
                        VwhubAgent.log("PLUGIN_ACTION_ERROR " + error);
                    } finally {
                        long ms = (System.nanoTime() - a0) / 1_000_000L;
                        if (ms >= 30) VwhubAgent.log("PLUGIN_ACTION_MS id=" + id + " ms=" + ms);
                    }
                }
            }
        });
        children.add((WidgetModel) button);
        if (caption != null && !caption.isEmpty()) {
            TextArea label = label(id + "Label", caption, x, y, w, h, size, color, align, 1, font);
            label.set_alignmentHorizontal(align);
            children.add((WidgetModel) label);
        }
    }

    private TextArea label(String name, String text, int x, int y, int w, int h, int size, Color color, int align) {
        return label(name, text, x, y, w, h, size, color, align, 1, FONT);
    }

    private TextArea label(String name, String text, int x, int y, int w, int h, int size, Color color, int align, int lines) {
        return label(name, text, x, y, w, h, size, color, align, lines, FONT);
    }

    private TextArea label(String name, String text, int x, int y, int w, int h, int size, Color color, int align, int lines, String font) {
        TextAreaParams params = geometry(new TextAreaParams(), x, y, w, h);
        params.font = new FontAttribs(font, size);
        params.colorBackground = new Color(new Color4b(0, 0, 0, 0));
        params.colorForeground = color;
        params.text = text;
        params.alignmentHorizontal = align;
        params.alignmentVertical = 1;
        params.visualLineCount = Math.max(1, lines);
        TextArea area = new TextArea();
        area.init((WidgetParams) params, "PluginManager." + name, -1);
        area.setUI((WidgetUI) new TextAreaUI());
        children.add((WidgetModel) area);
        return area;
    }

    private static <T extends WidgetParams> T geometry(T params, int x, int y, int w, int h) {
        params.x = x;
        params.y = y;
        params.width = w;
        params.height = h;
        params.visible = true;
        params.enabled = true;
        params.availableInVariant = true;
        params.layoutable = false;
        return params;
    }

    private static Color[] colors(Color normal, Color active) {
        return new Color[] { normal, active, active, normal, normal, active };
    }

    private static Color color(int r, int g, int b) {
        return new Color(new Color4b(r, g, b));
    }

    private static String trim(double v) {
        if (Math.abs(v - Math.rint(v)) < 0.05) return String.valueOf((long) Math.rint(v));
        return String.format("%.1f", v);
    }

    /** 电量：固定显示一位小数；值为 0 时显示 0，不带 .0。 */
    private static String formatSoc(double v) {
        if (Math.abs(v) < 0.05) return "0";
        return String.format(java.util.Locale.US, "%.1f", v);
    }

    private static String headingWord(double deg) {
        // 24 方位比 8 方位更细：例如 145° → 东南偏南
        String[] dirs = {
                "北", "北偏东", "东北偏北", "东北", "东北偏东", "东偏北",
                "东", "东偏南", "东南偏东", "东南", "东南偏南", "南偏东",
                "南", "南偏西", "西南偏南", "西南", "西南偏西", "西偏南",
                "西", "西偏北", "西北偏西", "西北", "西北偏北", "北偏西"
        };
        int idx = ((int) Math.round(deg / 15.0)) % 24;
        if (idx < 0) idx += 24;
        return dirs[idx];
    }

    private static final class EmptyUI implements WidgetUI {
        private WidgetModel widget;
        public void init() {}
        public void deInit() {}
        public WidgetModel getWidget() { return widget; }
        public void setWidget(WidgetModel widget) { this.widget = widget; }
        public void paint(Graphics3D g3d, de.vw.mib.widgets.models.ViewModel viewModel, WidgetModel w,
                          Rectangle clip, Rectangle bounds, boolean enabled, float alpha, int mode) {}
    }

    /** 左侧主菜单栏透明热区：点系统自带的九宫格/主菜单按钮时关闭本页；通知中心打开时放行给原厂 MainBar 的叉号按钮。 */
    private static View createDockHome(int x, int y, int w, int h, Container host, Runnable action) {
        ViewParams params = geometry(new ViewParams(), x, y, w, h);
        params.colorBackground = new Color(new Color4b(0, 0, 0, 0));
        params.backgroundType = 1;
        params.opaque = false;
        params.covering = false;
        params.touchForwardingMode = 0;
        View hotspot = new View();
        hotspot.init((WidgetParams) params, "PluginManager.DockHome", -1);
        hotspot.setUI((WidgetUI) new EmptyUI());
        hotspot.setController((WidgetController) new DefaultViewController() {
            private boolean down;
            public boolean consumeTouchEvent(TouchEvent touchEvent) {
                int type = touchEvent.getType();
                if (type == TouchEvent.PRESS) {
                    if (isControlCenterOpen(host)) {
                        down = false;
                        VwhubAgent.log("DOCK_HOME_PASS_NOTIF");
                        return false;
                    }
                    down = true;
                    return true;
                }
                if (type == TouchEvent.RELEASE) {
                    boolean fire = down; down = false;
                    if (fire) {
                        VwhubAgent.log("DOCK_HOME_TAP");
                        try { action.run(); } catch (Throwable error) { VwhubAgent.log("DOCK_HOME_ERROR " + error); }
                    }
                    return fire;
                }
                return down;
            }
        });
        return hotspot;
    }

    private static boolean isControlCenterOpen(Container host) {
        try {
            return findOpenControlCenter(host, 9);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean findOpenControlCenter(WidgetModel w, int depth) {
        if (w == null || depth < 0) return false;
        try {
            if (w instanceof WindowWidget) {
                WindowWidget win = (WindowWidget) w;
                if (win.get_width() >= 300 && win.get_height() >= 300
                        && win.get_y() > -win.get_height() + 100
                        && isControlCenterWindow(win) && effectiveVisible(win)) {
                    return true;
                }
            }
            if (w instanceof Container) {
                WidgetModel[] children = ((Container) w).getChildren();
                if (children != null) for (WidgetModel child : children) {
                    if (findOpenControlCenter(child, depth - 1)) return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean isControlCenterWindow(WidgetModel w) {
        try {
            WidgetModel p = w.getParent();
            int d = 0;
            while (p != null && d++ < 8) {
                String n = p.get_name();
                if ("ScreenAreaControlCenter".equals(n) || "SYSTEM_CONTROLCENTER_MAIN".equals(n)) return true;
                p = p.getParent();
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean effectiveVisible(WidgetModel w) {
        try {
            int d = 0;
            while (w != null && d++ < 20) {
                if (!w.is_visible()) return false;
                w = w.getParent();
            }
            return true;
        } catch (Throwable ignored) { return false; }
    }

    static PluginPage open(Container stage) {
        PluginPage page = new PluginPage(stage);
        WidgetModel[] current = page.host.getChildren();
        if (page.baseX > 20) {
            // 左侧中间的小方块「主菜单/返回」热区：只覆盖该按钮，避开顶部通知图标
            int hy = 285;
            int hh = 175;
            page.dockHome = createDockHome(0, hy, page.baseX, hh, page.host, page::close);
        }
        page.mountBelowSystemOverlays();
        page.attached = true;
        page.view.init();
        page.view.activate();
        if (page.dockHome != null) {
            page.dockHome.init();
            page.dockHome.activate();
        }
        page.build();
        page.lastSig = page.signature();
        page.refreshState();
        VwhubAgent.log("PLUGIN_HOTSPOT baseX=" + page.baseX + " baseY=" + page.baseY + " W=" + page.W + " H=" + page.H);
        return page;
    }

    boolean isMounted() {
        return attached && view.is_activated();
    }

    boolean isAttached() {
        if (!attached) return false;
        WidgetModel[] current = host.getChildren();
        if (current == null) return false;
        for (WidgetModel child : current) if (child == view) return true;
        return false;
    }

    /** 把页面插在系统浮层（泊车/OPS、通知控制中心、弹窗）下面，避免盖住顶部下拉把手和通知抽屉。 */
    private void mountBelowSystemOverlays() {
        WidgetModel[] current = host.getChildren();
        if (current == null) return;
        List<WidgetModel> list = new ArrayList<>();
        for (WidgetModel w : current) if (w != view && w != dockHome) list.add(w);
        int viewAnchor = list.size();
        int parkingAnchor = list.size();
        int controlCenterAnchor = list.size();
        for (int i = 0; i < list.size(); i++) {
            String n = list.get(i).get_name();
            if ("ScreenAreaSpaceGesture".equals(n) && viewAnchor == list.size()) viewAnchor = i;
            if ("ScreenAreaParking".equals(n) && parkingAnchor == list.size()) parkingAnchor = i;
            if ("ScreenAreaControlCenter".equals(n) && controlCenterAnchor == list.size()) controlCenterAnchor = i;
        }
        if (viewAnchor == list.size()) {
            viewAnchor = parkingAnchor != list.size() ? parkingAnchor : controlCenterAnchor;
        }
        // 页面本体在系统手势层之下；左侧热区要盖过原厂 MainBar 的主菜单按钮，
        // 但仍放在 Parking / ControlCenter / 系统弹窗之下。
        int dockAnchor = parkingAnchor != list.size() ? parkingAnchor : controlCenterAnchor;
        if (dockHome != null) list.add(dockAnchor, dockHome);
        list.add(viewAnchor, view);
        host.setChildren(list.toArray(new WidgetModel[0]));
    }

    void ensureOnTop() {
        if (!attached) return;
        WidgetModel[] current = host.getChildren();
        if (current == null || current.length == 0) return;
        mountBelowSystemOverlays();
        if (!view.is_activated()) {
            view.init();
            view.activate();
        }
        VwhubAgent.log("PLUGIN_REATTACH children=" + current.length);
        view.invalidate();
    }

    private boolean yielded;

    void setYielded(boolean hide) {
        if (!attached || yielded == hide) return;
        yielded = hide;
        try {
            view.set_visible(!hide);
            if (dockHome != null) dockHome.set_visible(!hide);
            if (!hide) ensureOnTop();
            view.invalidate();
            view.repaint();
            host.repaint();
            VwhubAgent.log("PLUGIN_YIELD hide=" + hide);
        } catch (Throwable error) {
            VwhubAgent.log("PLUGIN_YIELD_ERR " + error);
        }
    }

    void close() {
        if (!attached) return;
        attached = false;
        long c0 = System.nanoTime();
        try {
            if (view.is_activated()) view.deActivate();
        } finally {
            long c1 = System.nanoTime();
            WidgetModel[] next = Arrays.stream(host.getChildren())
                    .filter(widget -> widget != view && widget != dockHome).toArray(WidgetModel[]::new);
            host.setChildren(next);
            host.repaint();
            long c2 = System.nanoTime();
            if (dockHome != null) {
                try { if (dockHome.is_activated()) dockHome.deActivate(); } catch (Throwable ignored) {}
                try { dockHome.deInit(); } catch (Throwable ignored) {}
                dockHome = null;
            }
            view.deInit();
            long c3 = System.nanoTime();
            VwhubAgent.log("PLUGIN_CLOSE_MS deact=" + (c1 - c0) / 1_000_000L + " set=" + (c2 - c1) / 1_000_000L
                    + " deinit=" + (c3 - c2) / 1_000_000L + " total=" + (c3 - c0) / 1_000_000L);
        }
    }
}