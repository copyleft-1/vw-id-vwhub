package vwhub;

import de.vw.mib.configuration.SkinInformationReceiver;
import de.vw.mib.configuration.SkinInformationService;
import de.vw.mib.event.TouchEvent;
import de.vw.mib.graphics.Color;
import de.vw.mib.graphics.Color4b;
import de.vw.mib.graphics.Graphics3D;
import de.vw.mib.graphics.Rectangle;
import de.vw.mib.graphics.drawable.DrawableManager;
import de.vw.mib.graphics.drawable.image.ImageDrawable;
import de.vw.mib.graphics.drawable.shape.EllipseDrawable;
import de.vw.mib.graphics.drawable.shape.RectangleDrawable;
import de.vw.mib.graphics.image.BufferImage;
import de.vw.mib.graphics.image.ImageFormat;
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
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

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

    private volatile boolean closed;
    private volatile ScheduledFuture<?> pollFuture;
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
    // 扩展车况：/api/charging 的本次电量/预计充满，/api/vehicle 的电源、12V、车外温度、GPS
    private Double chargeEnergy = null;
    private Double remainMin = null;
    private String powerTxt = "";
    private String battTxt = "";
    private String ignition = "";
    private String parkBrake = "";
    private String drivingReady = "";
    private Double outsideTemp = null;
    private Double lvVolt = null;
    private Double gpsAlt = null;
    private Double gpsLat = null;
    private Double gpsLon = null;
    private Integer gpsSats = null;

    private String version = "";
    private boolean serviceOk;
    // 后端缓存数据的年龄（毫秒）：用于页脚标注“数据已有 N 秒未更新”，不拿旧值冒充实时值
    private Double chgAgeMs = null;
    private Double vehAgeMs = null;
    private volatile boolean firstPollDone;
    private boolean live = true;   // 真机取到管理服务后为 true；取不到则一直用演示数据
    private String lastSig = "";
    private volatile long lastBuildAt;

// 配色：夜间对齐原车 ID.3 / MIB3 暗色主界面；日间跟随系统浅色主题
    private boolean day;
    private Color bg() { return day ? color(244, 245, 247) : color(0, 0, 0); }
    private Color card() { return day ? color(255, 255, 255) : color(26, 26, 26); }
    private Color tile() { return day ? color(232, 234, 238) : color(40, 40, 40); }
    private Color tileHi() { return day ? color(214, 218, 224) : color(54, 54, 56); }
    private Color divider() { return day ? color(224, 227, 232) : color(42, 42, 44); }
    private Color fg() { return day ? color(24, 26, 30) : color(245, 245, 247); }
    private Color muted() { return day ? color(94, 100, 108) : color(176, 176, 181); }
    private Color muted2() { return day ? color(128, 134, 144) : color(126, 126, 131); }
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
                boolean systemDay = isSystemDayMode();
                boolean modeChanged = (systemDay != day);
                day = systemDay;
                try {
                    if (modeChanged) view.set_colorBackground(bg());
                } catch (Throwable ignored) {}
                boolean accentChanged = refreshAccent();
                if (modeChanged || accentChanged) build();
            } catch (Throwable error) {
                VwhubAgent.log("THEME_REBUILD_ERROR " + error);
            }
        });
    }
    private Color green() { return day ? color(42, 160, 96) : color(88, 210, 124); }
    private Color yellow() { return day ? color(180, 130, 0) : color(245, 196, 60); }
    private Color red() { return day ? color(210, 45, 35) : color(235, 80, 72); }
    private Color track() { return day ? color(210, 214, 220) : color(52, 52, 55); }
    private Color pink() { return day ? color(190, 45, 95) : color(240, 92, 142); }

    private PluginPage(Container stage) {
        this.day = isSystemDayMode();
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
        // 首次拉取放在独立线程立刻执行，不再排在单线程定时器队列后面等 3 秒
        final long started = System.nanoTime();
        Thread first = new Thread(() -> {
            try { pollOnce(); } catch (Throwable ignored) {}
            firstPollDone = true;
            if (closed || !attached) return;
            if (!isAttached()) { try { close(); } catch (Throwable ignored) {} return; }
            boolean ready = carKnown && soc != null && range != null && odo != null;
            long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
            VwhubAgent.log("PLUGIN_FIRST_POLL_MS total=" + elapsedMs + " ready=" + ready
                    + " serviceOk=" + serviceOk + " soc=" + soc + " range=" + range + " odo=" + odo);
            checkSignature();
            long next = (ready || elapsedMs > 15000) ? 10000 : 1000;
            schedulePoll(next);
        }, "PluginPageFirstPoll");
        first.setDaemon(true);
        first.start();
    }

    private void schedulePoll(long delayMs) {
        synchronized (this) {
            if (closed || !attached) return;
            if (pollFuture != null) pollFuture.cancel(false);
            pollFuture = TIMER.schedule(new Runnable() {
                public void run() {
                    if (closed || !attached) return;
                    // 若页面已被新版 agent 热更新摘掉，旧页面的定时器自行退出，不再轮询/重绘
                    if (!isAttached()) { try { close(); } catch (Throwable ignored) {} return; }
                    try { pollOnce(); } catch (Throwable ignored) {}
                    if (closed || !attached) return;
                    checkSignature();
                    boolean ready = carKnown && soc != null && range != null && odo != null;
                    long next = ready ? 10000 : 1000;
                    schedulePoll(next);
                }
            }, delayMs, TimeUnit.MILLISECONDS);
        }
    }

    private void pollOnce() {
        try {
            if (refreshAccent()) {
                VwhubAgent.later(this::build);
            }
        } catch (Throwable ignored) {}
        if (closed || !attached || !live) return;
        try {
            // 核心接口并发取，首屏耗时取最慢的一个（通常几十毫秒），而不是把 4 个超时叠加起来。
            final String[] urls = {
                BASE + "/api/charging", BASE + "/api/vehicle",
                BASE + "/api/state", BASE + "/api/version"
            };
            final String[] body = new String[4];
            Thread[] fetchers = new Thread[4];
            for (int i = 0; i < 4; i++) {
                final int idx = i;
                fetchers[i] = new Thread(() -> {
                    try { body[idx] = httpGet(urls[idx]); } catch (Throwable ignored) {}
                }, "PluginCoreFetch" + i);
                fetchers[i].setDaemon(true);
                fetchers[i].start();
            }
            long deadline = System.currentTimeMillis() + 900L;
            for (Thread t : fetchers) {
                long remain = deadline - System.currentTimeMillis();
                if (remain > 0) t.join(remain);
            }
            boolean anyCore = false;
            if (body[0] != null) { try { parseCharging(body[0]); anyCore = true; } catch (Throwable ignored) {} }
            if (body[1] != null) { try { parseVehicle(body[1]); anyCore = true; } catch (Throwable ignored) {} }
            if (body[2] != null) {
                try { parseState(body[2]); serviceOk = true; anyCore = true; }
                catch (Throwable ignored) {}
            } else if (!anyCore) {
                serviceOk = false;
            }
            if (body[3] != null) {
                try {
                    String v = str(body[3], "version");
                    if (v != null) version = v;
                } catch (Throwable ignored) {}
            }
            checkSignature();
            if (closed || !attached) return;
            if (!serviceOk) return; // 服务还没起来：跳过辅助接口，等 300ms 快速重试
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
        } catch (Throwable ignored) {
        }
    }

    private void checkSignature() {
        String sig = signature();
        long sinceBuildMs = (System.nanoTime() - lastBuildAt) / 1_000_000L;
        if (!sig.equals(lastSig) && sinceBuildMs > 150) {
            lastSig = sig;
            VwhubAgent.later(() -> { if (attached && !closed) build(); });
        }
    }

    private String signature() {
        return carKnown + "|" + soc + "|" + power + "|" + chgState + "|" + plugged + "|" + ac + "|" + dc + "|" + chgOk
                + "|" + range + "|" + odo + "|" + heading + "|" + chargeEnergy + "|" + remainMin
                + "|" + powerTxt + "|" + battTxt + "|" + ignition + "|" + parkBrake + "|" + drivingReady
                + "|" + outsideTemp + "|" + lvVolt + "|" + gpsAlt + "|" + gpsLat + "|" + gpsLon + "|" + gpsSats
                + "|" + brightness + "|" + minLimit + "|" + scanMs
                + "|" + scanOk + "|" + ons + "|" + pausables + "|" + version
                + "|" + serviceOk + "|" + firstPollDone
                + "|" + ageBucket(chgAgeMs) + "|" + ageBucket(vehAgeMs);
    }

    // 数据年龄按 5 秒分桶，只用于触发页脚“数据更新于 N 秒前”的刷新
    private static long ageBucket(Double ageMs) {
        if (ageMs == null || ageMs < 0) return -1;
        if (ageMs <= 5000) return 0;
        return (long) (ageMs / 5000.0);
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
        // 后端每次都返回完整字段：新鲜时给值，超过 30 秒的旧值直接给 null，这里照单全收（会清掉旧显示）
        Boolean ok = bool(body, "ok");
        chgAgeMs = num(body, "age_ms");
        boolean never = chgAgeMs != null && chgAgeMs < 0;
        if (ok != null) chgOk = never ? true : ok;
        soc = num(body, "soc");
        power = num(body, "power");
        String u = str(body, "unit"); if (u != null && !u.isEmpty()) unit = u;
        String st = str(body, "state"); chgState = st == null ? "" : st;
        Boolean pl = bool(body, "plugged"); plugged = pl != null && pl;
        String a = str(body, "ac"); ac = a == null ? "" : a;
        String d = str(body, "dc"); dc = d == null ? "" : d;
        chargeEnergy = num(body, "energy");
        remainMin = num(body, "remain");
        if (!never && (ok != null || soc != null || power != null || !chgState.isEmpty())) carKnown = true;
    }

    private void parseVehicle(String body) {
        if (body == null) return;
        vehAgeMs = num(body, "age_ms");
        range = num(body, "range");
        odo = num(body, "odo");
        heading = num(body, "heading");
        String p = str(body, "power"); powerTxt = p == null ? "" : p;
        String b = str(body, "batt"); battTxt = b == null ? "" : b;
        String ig = str(body, "ignition"); ignition = ig == null ? "" : ig;
        String pb = str(body, "park_brake"); parkBrake = pb == null ? "" : pb;
        String dr = str(body, "driving_ready"); drivingReady = dr == null ? "" : dr;
        outsideTemp = num(body, "outside_temp");
        lvVolt = num(body, "lv_volt");
        if (body.contains("\"gps\":")) {
            gpsAlt = num(body, "altitude");
            gpsLat = num(body, "lat");
            gpsLon = num(body, "lon");
            Double s = num(body, "sats");
            gpsSats = s == null ? null : (int) Math.round(s);
        } else {
            gpsAlt = null;
            gpsLat = null;
            gpsLon = null;
            gpsSats = null;
        }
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
        conn.setConnectTimeout(400);
        conn.setReadTimeout(700);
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
        private static boolean tapLogged;   // 只报一次「点按 → 首帧」耗时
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
            long tapAt = VwhubAgent.tapAtNanos;
            if (tapAt > 0 && !ShapeLayerUI.tapLogged) {
                ShapeLayerUI.tapLogged = true;
                VwhubAgent.log("PLUGIN_TAP_TO_PAINT_MS total=" + (System.nanoTime() - tapAt) / 1_000_000L);
            }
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

            int headY = 22, headH = 60;
            int closeW = 112;
            int closeX = W - 44 - closeW;
            addRR(closeX, headY, closeW, headH, headH / 2, card());
            addClickable("PluginManager.Close", "退出", closeX, headY, closeW, headH, 30, fg(), 1, this::close);

            int tabW = 156, tabH = 60, tabGap = 12, tabY = headY;
            int tabTotalW = tabW * 3 + tabGap * 2;
            int tabsStart = (340 + closeX - tabTotalW) / 2;
            drawTabPill("TabCar", "车辆", tabsStart, tabY, tabW, tabH, tab == TAB_CAR, () -> selectTab(TAB_CAR));
            drawTabPill("TabLight", "灯带设置", tabsStart + tabW + tabGap, tabY, tabW, tabH, tab == TAB_LIGHT, () -> selectTab(TAB_LIGHT));
            drawTabPill("TabPlug", "插件", tabsStart + (tabW + tabGap) * 2, tabY, tabW, tabH, tab == TAB_PLUGINS, () -> selectTab(TAB_PLUGINS));

            if (tab == TAB_CAR) buildCarTab();
            else if (tab == TAB_LIGHT) buildLightTab();
            else buildPluginsTab();

            // 页脚状态
            int footY = H - 38;
            if (serviceOk) {
                long ageSec = -1;
                if (chgAgeMs != null && chgAgeMs >= 0) ageSec = Math.max(ageSec, Math.round(chgAgeMs / 1000.0));
                if (vehAgeMs != null && vehAgeMs >= 0) ageSec = Math.max(ageSec, Math.round(vehAgeMs / 1000.0));
                boolean stale = ageSec > 5;
                addCircle(46, footY + 18, 5, stale ? yellow() : green());
                label("Foot", "已连接车机服务" + (version.isEmpty() ? "" : " · v" + version)
                        + (stale ? " · 数据更新于 " + ageSec + " 秒前" : ""), 58, footY, W - 104, 36, 26, muted2(), 0);
            } else if (!firstPollDone) {
                addCircle(46, footY + 18, 5, muted2());
                label("Foot", "正在连接车机服务…", 58, footY, W - 104, 36, 26, muted2(), 0);
            } else {
                addCircle(46, footY + 18, 5, muted2());
                label("Foot", "未连接车机服务 127.0.0.1:8080", 58, footY, W - 104, 36, 26, muted2(), 0);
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
            try { if (dockHome != null) { dockHome.invalidate(); dockHome.repaint(); } } catch (Throwable ignored) {}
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
        addClickable("PluginManager." + id, caption, x, y, w, h, 30, selected ? accentFg() : muted(), 1, action, selected ? FONT_BOLD : FONT);
    }

    // ===== 页一：车辆（上方两大卡，下方 2×2 小格：基础车况 + 扩展车况）=====

    private void buildCarTab() {
        int x0 = 44, y0 = 112, x1 = W - 44, y1 = H - 46;
        int ch = y1 - y0;
        int gap = 16;

        // --- 左列：动力电池竖向主卡 ---
        int leftW = 390;
        int lx = x0, ly = y0;
        addRR(lx, ly, leftW, ch, 26, card());
        label("CarHead", "动力电池当前电量", lx + 28, ly + 24, leftW - 56, 42, 34, muted(), 0);
        boolean charging = "charging".equals(chgState) && power != null && power > 0.1;
        if (soc == null) label("SocState", "读取中…", lx + 28, ly + 64, leftW - 56, 28, 26, muted(), 0);
        String socNum = soc == null ? "--" : formatSoc(soc);
        Color socColor = fg();
        if (soc != null) {
            if (soc < 10) socColor = red();
            else if (soc < 20) socColor = yellow();
        }
        int socFont = socNum.length() >= 5 ? 84 : 100;
        label("SocVal", socNum, lx + 16, ly + 102, 270, 124, socFont, socColor, 0, 1, FONT_BOLD);
        if (soc != null) label("SocPct", "%", lx + 284, ly + 160, 90, 66, 54, socColor, 0, 1, FONT_BOLD);

        // 剩余续航独立面板
        int rpY = ly + 288, rpH = 132;
        addRR(lx + 28, rpY, leftW - 56, rpH, 20, tile());
        label("RangeCap", "剩余续航", lx + 48, rpY + 8, leftW - 96, 44, 32, muted(), 0);
        label("RangeVal", range == null ? "—" : trim(range) + " km", lx + 48, rpY + 60, leftW - 96, 64, 52, fg(), 0, 1, FONT_BOLD);

        // 细电量进度条
        double socPct = soc == null ? 0 : Math.max(0, Math.min(100, soc));
        int barW = leftW - 56, barH = 12, barY = ly + ch - 74;
        addRR(lx + 28, barY, barW, barH, 6, track());
        int fillW = (int) Math.round(barW * socPct / 100.0);
        if (fillW > 0) {
            addRR(lx + 28, barY, Math.min(barW, Math.max(fillW, barH)), barH, 6, charging ? green() : accent());
        }

        // --- 中列：充电功率 + 12V 电瓶重点卡 ---
        int midX = x0 + leftW + gap, midW = 435;
        int chgH = 330;
        addRR(midX, ly, midW, chgH, 26, card());
        label("ChgHead", "充电功率", midX + 28, ly + 18, midW - 56, 42, 34, muted(), 0);
        String kind = "connected".equals(dc) ? "直流快充" : ("connected".equals(ac) ? "交流慢充" : "");
        String st;
        boolean stGreen = false;
        if (!carKnown) st = "读取中…";
        else if (!chgOk) st = "充电服务未响应";
        else if (charging) {
            st = (kind.isEmpty() ? "" : kind + " · ") + "正在充电";
            stGreen = true;
        } else if ("chargingFinished".equals(chgState)) {
            st = (kind.isEmpty() ? "" : kind + " · ") + "已充满";
            stGreen = plugged;
        } else if (plugged) {
            st = (kind.isEmpty() ? "" : kind + " · ") + "已插枪 · 未充电";
            stGreen = true;
        } else st = "未插枪";
        String pwTxt = (power == null ? "-- kW" : String.format(java.util.Locale.US, "%.1f kW", power));
        int pwrFont = pwTxt.length() <= 6 ? 92 : (pwTxt.length() == 7 ? 82 : 72);
        label("PwrVal", pwTxt, midX + 26, ly + 90, midW - 52, 116, pwrFont, charging ? fg() : muted(), 0, 1, FONT_BOLD);

        List<String> details = new ArrayList<>();
        if (remainMin != null && remainMin > 0) details.add("预计充满 " + fmtMinutes(remainMin));
        if (chargeEnergy != null && chargeEnergy > 0) details.add(String.format(java.util.Locale.US, "本次 %.2f kWh", chargeEnergy));
        Color stColor = stGreen ? green() : muted();
        int pillX = midX + 28, pillY = ly + chgH - 82, pillH = 58;
        int stFont = st.length() > 8 ? 28 : 34;
        int pillW = Math.min(midW - 56, Math.max(178, 52 + st.length() * stFont + 24));
        addRR(pillX, pillY, pillW, pillH, 29, tile());
        addCircle(pillX + 32, pillY + 29, 7, stColor);
        label("ChgState", st, pillX + 52, pillY + 7, Math.max(80, pillW - 64), 44, stFont, stColor, 0);
        if (!details.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < details.size(); i++) {
                if (i > 0) sb.append(" · ");
                sb.append(details.get(i));
            }
            label("ChgDetail", sb.toString(), midX + 28, pillY - 34, midW - 56, 28, 22, muted2(), 2);
        }

        // 12V 电瓶重点卡（紧凑高度）
        int vY = ly + chgH + 14, vH = ch - chgH - 14;
        addRR(midX, vY, midW, vH, 22, day ? color(232, 234, 238) : color(44, 44, 47));
        label("Batt12Cap", "12V 电瓶", midX + 28, vY + 18, midW - 56, 38, 30, muted(), 0);
        String batt12 = battTxt.isEmpty() ? "—" : battTxt;
        Color batt12Color = battTxt.isEmpty() ? muted() : (battTxt.contains("正常") ? green() : yellow());
        label("Batt12Val", batt12, midX + 24, vY + 66, midW - 52, 70, 52, batt12Color, 0, 1, FONT_BOLD);
        String pwrVal = powerTxt.isEmpty() ? (carKnown ? "—" : "读取中…") : powerTxt;
        int capY = vY + vH - 54;
        label("Batt12SubCap", "整车电源", midX + 28, capY, 120, 34, 26, muted(), 0);
        int pwrSubFont = pwrVal.length() <= 4 ? 38 : (pwrVal.length() <= 6 ? 32 : 26);
        Color pwrColor = "已上电".equals(pwrVal) ? green() : ("已断电".equals(pwrVal) || "正在关机".equals(pwrVal) ? muted() : fg());
        label("Batt12Sub", pwrVal, midX + 144, capY - 6, midW - 144 - 28 - ((lvVolt != null && lvVolt > 1) ? 104 : 0), 46, pwrSubFont, pwrColor, 0, 1, FONT_BOLD);
        if (lvVolt != null && lvVolt > 1) {
            label("Batt12Volt", String.format(java.util.Locale.US, "%.1f V", lvVolt), midX + midW - 128, capY, 100, 34, 26, muted(), 2);
        }

        // --- 右列：总里程 + 行驶方向（含海拔/卫星）两张卡 ---
        int rx = midX + midW + gap, rw = x1 - rx;
        int rY0 = ly, rH0 = 180;
        int rY1 = ly + 196, rH1 = ch - 196;
        addRR(rx, rY0, rw, rH0, 22, tile());
        addRR(rx, rY1, rw, rH1, 22, tile());

        label("StatC0", "总里程（出厂后）", rx + 24, rY0 + 14, rw - 48, 38, 32, muted(), 0);
        label("StatV0", odo == null ? "—" : String.format(java.util.Locale.US, "%,d km", Math.round(odo)),
                rx + 24, rY0 + 72, rw - 48, 72, 52, fg(), 0, 1, FONT_BOLD);

        label("LocTitle", "行驶方向", rx + 24, rY1 + 16, rw - 48, 40, 32, muted(), 0);
        if (heading != null) {
            String word = headingWord(heading);
            int dirFont = 58;
            int wordW = word.length() * dirFont;
            label("StatV1", word, rx + 24, rY1 + 68, wordW + 8, 84, dirFont, fg(), 0, 1, FONT_BOLD);
            int iconSize = 60;
            addHeadingIcon(rx + 24 + wordW + 16, rY1 + 68 + (84 - iconSize) / 2, iconSize, heading);
        } else {
            label("StatV1", "—", rx + 24, rY1 + 68, rw - 48, 84, 50, fg(), 0, 1, FONT_BOLD);
        }
        addRR(rx + 24, rY1 + 158, rw - 48, 2, 1, track());
        label("AltCap", "海拔", rx + 24, rY1 + 194, 120, 36, 28, muted(), 0);
        label("AltVal", gpsAlt == null ? "—" : String.format(java.util.Locale.US, "%.0f 米", gpsAlt),
                rx + 24, rY1 + 232, 190, 64, 50, fg(), 0, 1, FONT_BOLD);
        label("SatCap", "卫星", rx + 214, rY1 + 194, 120, 36, 28, muted(), 0);
        label("SatVal", gpsSats == null ? "—" : gpsSats + " 颗",
                rx + 214, rY1 + 232, rw - 238, 64, 50, fg(), 0, 1, FONT_BOLD);
    }

    private void drawStatTile(int idx, int tx, int ty, int tw, int th, String cap, String val, String sub) {
        drawStatTile(idx, tx, ty, tw, th, cap, val, sub, 38);
    }

    private void drawStatTile(int idx, int tx, int ty, int tw, int th, String cap, String val, String sub, int valFont) {
        label("StatC" + idx, cap, tx + 18, ty + 10, tw - 36, 30, 24, muted(), 0);
        label("StatV" + idx, val, tx + 18, ty + 46, tw - 36, 56, valFont, fg(), 0, 1, FONT_BOLD);
        if (sub != null && !sub.isEmpty()) {
            label("StatS" + idx, sub, tx + 18, ty + 104, tw - 36, 28, 22, muted2(), 0);
        }
    }

    private static String fmtMinutes(double min) {
        int m = (int) Math.round(min);
        if (m >= 60) return (m / 60) + " 小时 " + (m % 60) + " 分";
        return m + " 分钟";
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
        addRR(swX, swY, swW, swH, 16, on ? accent() : (day ? color(198, 202, 208) : color(62, 62, 65)));
        addClickable("PluginManager.Toggle" + idx, on ? "已启用" : "已禁用", swX, swY, swW, swH, 26,
                on ? accentFg() : (day ? color(90, 95, 102) : color(200, 200, 205)), 1, () -> toggle(idx), on ? FONT_BOLD : FONT);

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
        DefaultPushButtonController controller = new DefaultPushButtonController() {
            public boolean consumeTouchEvent(TouchEvent touchEvent) {
                if (touchEvent.getType() == TouchEvent.PRESS) {
                    try { playFeedbackToneTap(); } catch (Throwable ignored) {}
                }
                return super.consumeTouchEvent(touchEvent);
            }
        };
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

    /** 电量：固定保留一位小数。 */
    private static String formatSoc(double v) {
        return String.format(java.util.Locale.US, "%.1f", v);
    }

    private static String formatCoord(double v, boolean isLat) {
        String dir = isLat ? (v >= 0 ? "北纬" : "南纬") : (v >= 0 ? "东经" : "西经");
        double a = Math.abs(v);
        int d = (int) Math.floor(a);
        double mf = (a - d) * 60.0;
        int m = (int) Math.floor(mf + 1e-9);
        int s = (int) Math.round((mf - m) * 60.0);
        if (s >= 60) { s -= 60; m++; }
        if (m >= 60) { m -= 60; d++; }
        return dir + d + "度" + m + "分" + s + "秒";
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

    private static final AtomicLong HEADING_IMAGE_ID = new AtomicLong(41_000_000L);

    private void addHeadingIcon(int x, int y, int size, double deg) {
        TextAreaParams params = geometry(new TextAreaParams(), 0, 0, W, H);
        params.font = new FontAttribs(FONT, 14);
        params.colorBackground = new Color(new Color4b(0, 0, 0, 0));
        params.colorForeground = new Color(new Color4b(0, 0, 0, 0));
        params.text = "";
        params.visualLineCount = 1;
        TextArea area = new TextArea();
        area.init((WidgetParams) params, "PluginManager.HeadingIcon", -1);
        area.setUI((WidgetUI) new HeadingIconUI(x, y, size, deg));
        children.add((WidgetModel) area);
    }

    private static final class HeadingIconUI implements WidgetUI {
        private final int x, y, size;
        private final double deg;
        private WidgetModel widget;
        private ImageDrawable image;

        HeadingIconUI(int x, int y, int size, double deg) {
            this.x = x; this.y = y; this.size = Math.max(16, size); this.deg = deg;
        }
        public void init() {}
        public void deInit() {
            try { if (image != null) image.dispose(); } catch (Throwable ignored) {}
            image = null;
        }
        public WidgetModel getWidget() { return widget; }
        public void setWidget(WidgetModel widget) { this.widget = widget; }

        public void paint(Graphics3D g3d, de.vw.mib.widgets.models.ViewModel viewModel, WidgetModel wm,
                          Rectangle clip, Rectangle bounds, boolean enabled, float alpha, int mode) {
            try {
                if (image == null) {
                    DrawableManager dm = g3d.getDrawableManager();
                    image = dm.createImageDrawable();
                    if (image == null) return;
                    byte[] px = render(size, deg);
                    BufferImage bi = new BufferImage(HEADING_IMAGE_ID.getAndIncrement(), ByteBuffer.wrap(px),
                            ImageFormat.COLOR_RGBA8, size, size);
                    image.setImage(bi);
                    image.setSourceX(0);
                    image.setSourceY(0);
                    image.setSourceWidth(size);
                    image.setSourceHeight(size);
                    image.setDestinationX(x);
                    image.setDestinationY(y);
                    image.setDestinationWidth(size);
                    image.setDestinationHeight(size);
                }
                try { g3d.setBlendingEnabled(true); } catch (Throwable ignored) {}
                image.draw();
            } catch (Throwable ignored) {}
        }

        private static byte[] render(int s, double headingDeg) {
            int ss = 4;
            double c = s / 2.0;
            double ringR = s * 0.415;
            double ringHalf = s * 0.028;
            double front = s * 0.345;
            double tail = s * 0.275;
            double halfW = s * 0.155;
            double hubGap = s * 0.075;
            double hubDot = s * 0.036;
            double rad = Math.toRadians(headingDeg);
            double cos = Math.cos(rad), sin = Math.sin(rad);
            byte[] px = new byte[s * s * 4];
            int p = 0;
            for (int yy = 0; yy < s; yy++) {
                for (int xx = 0; xx < s; xx++, p += 4) {
                    double sumA = 0, sumR = 0, sumG = 0, sumB = 0;
                    for (int sy = 0; sy < ss; sy++) {
                        for (int sx = 0; sx < ss; sx++) {
                            double qx = xx + (sx + 0.5) / ss - c;
                            double qy = yy + (sy + 0.5) / ss - c;
                            // 逆旋转到“航向朝上”的本地坐标
                            double lx = qx * cos + qy * sin;
                            double ly = -qx * sin + qy * cos;
                            double dist = Math.sqrt(lx * lx + ly * ly);
                            int r = 0, g = 0, b = 0, a = 0;
                            if (dist <= hubDot) {
                                r = 245; g = 245; b = 247; a = 255;
                            } else if (dist > hubGap) {
                                if (Math.abs(dist - ringR) <= ringHalf) {
                                    r = 150; g = 150; b = 155; a = 175;
                                }
                                if (pointInTri(lx, ly, 0, -front, halfW, 0, -halfW, 0)) {
                                    r = 245; g = 245; b = 247; a = 255;
                                } else if (pointInTri(lx, ly, 0, tail, halfW, 0, -halfW, 0)) {
                                    r = 138; g = 138; b = 143; a = 235;
                                }
                            }
                            sumA += a;
                            sumR += r * a;
                            sumG += g * a;
                            sumB += b * a;
                        }
                    }
                    int n = ss * ss;
                    double outA = sumA / n;
                    if (sumA > 0.5) {
                        px[p] = (byte) Math.round(sumR / sumA);
                        px[p + 1] = (byte) Math.round(sumG / sumA);
                        px[p + 2] = (byte) Math.round(sumB / sumA);
                        px[p + 3] = (byte) Math.round(outA);
                    }
                }
            }
            return px;
        }

        private static boolean pointInTri(double px, double py, double ax, double ay,
                                          double bx, double by, double cx, double cy) {
            double d1 = (px - bx) * (ay - by) - (ax - bx) * (py - by);
            double d2 = (px - cx) * (by - cy) - (bx - cx) * (py - cy);
            double d3 = (px - ax) * (cy - ay) - (cx - ax) * (py - ay);
            boolean neg = d1 < 0 || d2 < 0 || d3 < 0;
            boolean pos = d1 > 0 || d2 > 0 || d3 > 0;
            return !(neg && pos);
        }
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

    /** 左侧主菜单按钮上的 8 个小点，保持和原厂主菜单入口一致的外观。 */
    private static final class DockHomeUI implements WidgetUI {
        private final PluginPage page;
        private WidgetModel widget;
        private RectangleDrawable rect;
        private RoundRectCache roundCache;
        DockHomeUI(PluginPage page) { this.page = page; }
        public void init() {}
        public void deInit() {
            try { if (rect != null) rect.dispose(); } catch (Throwable ignored) {}
            if (roundCache != null) roundCache.clear();
            rect = null;
            roundCache = null;
        }
        public WidgetModel getWidget() { return widget; }
        public void setWidget(WidgetModel widget) { this.widget = widget; }
        public void paint(Graphics3D g3d, de.vw.mib.widgets.models.ViewModel viewModel, WidgetModel w,
                          Rectangle clip, Rectangle bounds, boolean enabled, float alpha, int mode) {
            try {
                // 通知中心/控制中心展开时完全让位，不绘制 8 点遮住原厂的关闭叉号
                if (page != null && isControlCenterOpen(page.host)) return;
                DrawableManager dm = g3d.getDrawableManager();
                // 左侧栏遮罩：夜间用黑色，日间跟随系统左侧浅色卡片，避免出现一块黑底
                if (rect == null) rect = dm.createRectangleDrawable();
                boolean systemDay = isSystemDayMode();
                rect.setColor(systemDay ? new Color4b(242, 242, 242, 255) : new Color4b(0, 0, 0, 255));
                rect.set(0, 0, w.get_width(), w.get_height());
                rect.draw();
                if (roundCache == null) roundCache = new RoundRectCache();
                try { g3d.setBlendingEnabled(true); } catch (Throwable ignored) {}
                int dot = 13, gapX = 8, gapY = 8, cols = 4, rows = 2;
                int totalW = cols * dot + (cols - 1) * gapX;
                int totalH = rows * dot + (rows - 1) * gapY;
                int left = 97 - totalW / 2;
                int top = 65 - totalH / 2;
                int rgb = page == null ? 0xECECEC : page.accentRgb;
                int rr = (rgb >> 16) & 255, gg = (rgb >> 8) & 255, bb = rgb & 255;
                for (int r = 0; r < rows; r++) {
                    for (int c = 0; c < cols; c++) {
                        // 原厂主菜单是圆角小方点，4×2 紧凑排列，不是圆点
                        roundCache.draw(dm, left + c * (dot + gapX), top + r * (dot + gapY), dot, dot, 2, rr, gg, bb);
                    }
                }
            } catch (Throwable ignored) {}
        }
    }

    /** 左侧主菜单栏透明热区：点系统自带的九宫格/主菜单按钮时关闭本页；通知中心打开时放行给原厂 MainBar 的叉号按钮。 */
    private static View createDockHome(int x, int y, int w, int h, Container host, PluginPage page, Runnable action) {
        ViewParams params = geometry(new ViewParams(), x, y, w, h);
        params.colorBackground = new Color(new Color4b(0, 0, 0, 0));
        params.backgroundType = 1;
        params.opaque = false;
        params.covering = false;
        params.touchForwardingMode = 0;
        View hotspot = new View();
        hotspot.init((WidgetParams) params, "PluginManager.DockHome", -1);
        hotspot.setUI((WidgetUI) new DockHomeUI(page));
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
                    try { playFeedbackToneTap(); } catch (Throwable ignored) {}
                    VwhubAgent.log("DOCK_HOME_TAP");
                    try { action.run(); } catch (Throwable error) { VwhubAgent.log("DOCK_HOME_ERROR " + error); }
                    return true;
                }
                if (type == TouchEvent.RELEASE) {
                    down = false;
                    return true;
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
                        && win.get_y() > -win.get_height() / 2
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
                if (n != null && (n.contains("ControlCenter") || n.contains("NotificationCenter") || n.contains("StatusBarExpanded"))) return true;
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

    private static boolean isSystemDayMode() {
        try {
            SkinInformationService sis = ServiceManager.skinInformationService;
            return sis != null && sis.getCurrentSkinMode() == SkinInformationService.SKINMODE_DAY;
        } catch (Throwable ignored) { return false; }
    }

    static PluginPage open(Container stage) {
        PluginPage page = new PluginPage(stage);
        WidgetModel[] current = page.host.getChildren();
        // 左侧中间的小方块「主菜单/返回」热区：只覆盖该按钮，避开上方话筒图标和下方空调区域
        int dockW = page.baseX;
        int hy = 285;
        int hh = 175;
        if (dockW > 20) {
            page.dockHome = createDockHome(0, hy, dockW, hh, page.host, page, page::close);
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
        long tapAt = VwhubAgent.tapAtNanos;
        if (tapAt > 0) {
            VwhubAgent.log("PLUGIN_TAP_TO_BUILD_MS total=" + (System.nanoTime() - tapAt) / 1_000_000L);
        }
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
        closed = true;
        try { if (pollFuture != null) pollFuture.cancel(false); } catch (Throwable ignored) {}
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