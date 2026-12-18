package vwhub;

import de.vw.mib.app.framework.AppDefinition;
import de.vw.mib.asl.api.system.ASLSystemAPI;
import de.vw.mib.asl.api.system.ASLSystemFactory;
import de.vw.mib.asl.api.system.KeyAdapter;
import de.vw.mib.asl.api.system.KeyListener;
import de.vw.mib.app.framework.assembly.CioFilterData;
import de.vw.mib.cio.CioActionParameters;
import de.vw.mib.cio.CioDictionary;
import de.vw.mib.cio.CioExecutor;
import de.vw.mib.cio.CioIntent;
import de.vw.mib.cio.ContentInformationObject;
import de.vw.mib.cio.app.framework.AppFrameworkCioFactory;
import de.vw.mib.configuration.ConfigurationManager;
import de.vw.mib.desktop.DesktopManager;
import de.vw.mib.desktop.ViewHandlerProvider;
import de.vw.mib.desktop.internal.DesktopManagerImpl;
import de.vw.mib.event.dispatcher.FrameworkEventDispatcher;
import de.vw.mib.timer.Invoker;
import de.vw.mib.viewmanager.internal.ViewHandler;
import de.vw.mib.widgets.Container;
import de.vw.mib.widgets.View;
import de.vw.mib.widgets.internal.ServiceManager;
import de.vw.mib.widgets.models.ViewModel;
import de.vw.mib.widgets.models.WidgetModel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;

/** Registers the "VW HUB" entry in the original app grid and hosts the VW HUB native page. */
public final class VwhubAgent {
    private static final String ACTION = "MenuAction";
    private static final String USAGE = "GridMenuAction";
    private static final String CIO_NAME = "PluginManagerAction";
    private static final String APP = "PluginManager";
    private static final String TITLE = "VW HUB";
    private static final String INTENT = APP + "Open";
    private static final AppDefinition DEFINITION = new AppDefinition.EmptyAppDefinition() {
        public String getAppName() { return APP; }
        public String getAppInstanceName() { return APP; }
    };
    private static final ScheduledExecutorService WORKERS = Executors.newScheduledThreadPool(1, r -> {
        Thread t = new Thread(r, "VwhubPanel");
        t.setDaemon(true);
        return t;
    });
    private static ContentInformationObject entry;
    private static PluginPage pluginPage;
    private static KeyAdapter homeKeyListener;
    private static java.util.concurrent.ScheduledFuture<?> yieldGuard;
    private static boolean yieldActive;
    private static String baseDir = "";

    private VwhubAgent() {}

    public static void agentmain(String options) {
        String[] parts = options.split("\n", -1);
        if (parts.length != 3) throw new IllegalArgumentException("Missing agent request");
        final String op = parts[0];
        final Path reply = Paths.get(parts[1]);
        final String jar = parts[2];
        WORKERS.execute(() -> {
            String result;
            try {
                result = run(op, jar);
            } catch (Throwable error) {
                Throwable cause = error.getCause() == null ? error : error.getCause();
                result = "ERROR " + cause.getClass().getSimpleName() + " " + String.valueOf(cause.getMessage()).replace('\n', ' ');
            }
            try {
                Files.write(reply.resolveSibling("reply.pending"), (result + "\n").getBytes(StandardCharsets.UTF_8));
                Files.move(reply.resolveSibling("reply.pending"), reply, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception ignored) {
            }
        });
    }

    private static String run(String op, String jar) throws Exception {
        if ("ping".equals(op)) return "ATTACH_OK java=" + System.getProperty("java.version");
        FutureTask<String> task = new FutureTask<>(() -> apply(op, jar));
        ((Invoker) service(FrameworkEventDispatcher.class)).invoke(task);
        return task.get(60, TimeUnit.SECONDS);
    }

    private static String apply(String op, String jar) {
        switch (op) {
            case "install": return install(jar);
            case "reload": return reload(jar);
            case "status": return status();
            case "cleanup": return cleanup();
            case "open": openPluginPage(); return "PLUGIN_OPEN_OK mounted=" + (pluginPage != null && pluginPage.isMounted());
            case "dump": return dumpTree();
            default: throw new IllegalArgumentException("Unknown operation " + op);
        }
    }

    private static String install(String jar) {
        CioDictionary dictionary = service(CioDictionary.class);
        String filter = gridFilter();
        CioIntent[] grid = dictionary.getCioIntentsByFilter(filter);
        if (grid == null || grid.length == 0) throw new IllegalStateException("Original app grid is not ready");
        Path icon = Paths.get(jar).resolveSibling("plugin-manager.png");
        baseDir = Paths.get(jar).toAbsolutePath().getParent().toString();
        if (!Files.isRegularFile(icon)) throw new IllegalStateException("VW HUB icon is missing");
        String iconUri = icon.toUri().toASCIIString();
        if (entry != null && entry.isRegistered()) return verify(filter, iconUri);
        if (entry == null && find(dictionary.getCioIntents(ACTION), INTENT) != null) throw new IllegalStateException("Intent already registered");
        if (entry == null) {
            entry = service(AppFrameworkCioFactory.class).createCio(DEFINITION)
                    .setCioName(CIO_NAME).setCioIntentName(INTENT)
                    .register(ACTION, USAGE, new CioExecutor() {
                        public boolean onCioIntentRegistration(ContentInformationObject cio) { return false; }
                        public void execute(ContentInformationObject cio, CioActionParameters parameters) {
                            tapAtNanos = System.nanoTime();
                            log("PLUGIN_MENU_ACTION id=" + cio.getCioIntentId());
                            openPluginPage();
                        }
                    });
            entry.setCustomTextOfVisualization(TITLE);
            entry.setCustomDynamicImage(new org.dsi.ifc.global.ResourceLocator(iconUri));
            entry.setAvailable(true);
            entry.setVisible(true);
        }
        String result = verify(filter, iconUri);
        startHomeKeyListener();
        return result;
    }

    /** 雷达/泊车弹层自动让位：检测到可见的 OPS/泊车组件时隐藏 VW HUB 页面，弹层结束再恢复。 */
    private static void startYieldGuard() {
        if (yieldGuard != null) return;
        yieldGuard = WORKERS.scheduleWithFixedDelay(() -> {
            final PluginPage plugin = pluginPage;
            if (plugin == null) return;
            try {
                FutureTask<Boolean> task = new FutureTask<>(() -> {
                    boolean active = radarOverlayVisible();
                    plugin.setYielded(active);
                    return active;
                });
                ((Invoker) service(FrameworkEventDispatcher.class)).invoke(task);
                boolean active = task.get(2, TimeUnit.SECONDS);
                if (active != yieldActive) {
                    yieldActive = active;
                    log("RADAR_YIELD active=" + active);
                }
            } catch (Throwable error) {
                log("RADAR_YIELD_ERR " + error);
            }
        }, 150, 250, TimeUnit.MILLISECONDS);
    }

    private static boolean radarOverlayVisible() {
        try {
            DesktopManager desktop = service(DesktopManager.class);
            if (!(desktop instanceof DesktopManagerImpl) || ((DesktopManagerImpl) desktop).getScreen() == null)
                return false;
            Container root = (Container) ((DesktopManagerImpl) desktop).getScreen();
            java.util.ArrayList<WidgetModel> stack = new java.util.ArrayList<>();
            stack.add(root);
            int visited = 0;
            while (!stack.isEmpty() && visited < 6000) {
                WidgetModel w = stack.remove(stack.size() - 1);
                visited++;
                if (w == null || !w.is_visible()) continue;
                if (isParkingWidget(w) && w.get_width() > 0 && w.get_height() > 0) {
                    if (!yieldActive) log("RADAR_MATCH cls=" + w.getClass().getName() + " name=" + w.get_name()
                            + " " + w.get_width() + "x" + w.get_height());
                    return true;
                }
                if (w instanceof Container) {
                    WidgetModel[] children = ((Container) w).getChildren();
                    if (children != null) {
                        for (WidgetModel child : children) if (child != null) stack.add(child);
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean isParkingWidget(WidgetModel w) {
        try {
            String cls = w.getClass().getName();
            if (cls.equals("de.vw.mib.widgets.OPS")) return true;
            String simple = cls.substring(cls.lastIndexOf('.') + 1);
            if (simple.equals("OPS") || simple.startsWith("OPS$")) return true;
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 通知中心/控制中心抽屉是 ScreenAreaControlCenter 里的 WindowWidget；关闭时停在屏幕上方 y≈-高度，打开时滑到 y≥0。 */
    private static boolean isControlCenterWindow(WidgetModel w) {
        try {
            String cls = w.getClass().getName();
            String simple = cls.substring(cls.lastIndexOf('.') + 1);
            if (!simple.equals("WindowWidget")) return false;
            int depth = 0;
            WidgetModel p = w.getParent();
            while (p != null && depth++ < 8) {
                String name = p.get_name();
                if (name != null && (name.equals("ScreenAreaControlCenter")
                        || name.equals("SYSTEM_CONTROLCENTER_MAIN"))) return true;
                p = p.getParent();
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean effectiveVisible(WidgetModel w) {
        try {
            int depth = 0;
            while (w != null && depth++ < 20) {
                if (!w.is_visible()) return false;
                w = w.getParent();
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 监听系统主页/菜单硬键：即使触摸层拦截不到物理按键，也能在按下时收起覆盖页。 */
    private static void startHomeKeyListener() {
        if (homeKeyListener != null) return;
        try {
            ASLSystemAPI api = ASLSystemFactory.getSystemApi();
            if (api == null) { log("HOMEKEY_API_NULL"); return; }
            KeyAdapter listener = new KeyAdapter() {
                public void onPressed(int key) { onSystemKey(key, "pressed"); }
                public void onLongPressed(int key) { onSystemKey(key, "long"); }
            };
            api.addKeyListener(KeyListener.KEY_HOME, listener);
            api.addKeyListener(KeyListener.KEY_MENU, listener);
            api.addKeyListener(KeyListener.KEY_PREVIOUS, listener);
            homeKeyListener = listener;
            log("HOMEKEY_REGISTERED");
        } catch (Throwable error) {
            log("HOMEKEY_INIT_ERROR " + error);
        }
    }

    private static void onSystemKey(int key, String action) {
        if (pluginPage == null) return;
        log("SYSTEM_KEY " + action + " key=" + key);
        try {
            later(() -> {
                if (pluginPage != null) {
                    try { pluginPage.close(); } catch (Throwable error) { log("HOMEKEY_CLOSE_ERROR " + error); }
                    pluginPage = null;
                }
            });
        } catch (Throwable error) {
            log("HOMEKEY_POST_ERROR " + error);
        }
    }

    private static String verify(String filter, String iconUri) {
        CioIntent[] intents = service(CioDictionary.class).getCioIntentsByFilter(filter);
        CioIntent plugin = find(intents, INTENT);
        if (plugin == null || entry == null || plugin.getCioIntentId() != entry.getCioIntentId()
                || !plugin.isVisible() || !plugin.isAvailable())
            throw new IllegalStateException("VW HUB entry missing from active grid");
        return "MENU_REGISTERED id=" + entry.getCioIntentId()
                + " filter=" + filter + " icon=" + (iconUri != null);
    }

    private static String dumpTree() {
        StringBuilder sb = new StringBuilder();
        try {
            DesktopManager desktop = service(DesktopManager.class);
            if (!(desktop instanceof DesktopManagerImpl) || ((DesktopManagerImpl) desktop).getScreen() == null)
                return "DUMP_ERR no screen";
            Container root = (Container) ((DesktopManagerImpl) desktop).getScreen();
            java.util.ArrayList<Object[]> stack = new java.util.ArrayList<>();
            stack.add(new Object[]{ root, 0 });
            int visited = 0;
            while (!stack.isEmpty() && visited < 6000) {
                Object[] item = stack.remove(stack.size() - 1);
                WidgetModel w = (WidgetModel) item[0];
                int depth = (Integer) item[1];
                visited++;
                if (w == null) continue;
                String cls = w.getClass().getName();
                String simple = cls.substring(cls.lastIndexOf('.') + 1);
                String name = String.valueOf(w.get_name());
                String lower = (simple + "|" + name).toLowerCase(java.util.Locale.US);
                boolean important = lower.contains("control") || lower.contains("notif")
                        || lower.contains("drawer") || lower.contains("popup")
                        || lower.contains("overlay") || lower.contains("panel")
                        || lower.contains("screenarea") || lower.contains("stage")
                        || lower.contains("status") || lower.contains("center");
                if (w.is_visible() && (depth <= 4 || important)) {
                    sb.append(depth).append('/').append(simple).append('/').append(name)
                            .append('/').append(w.get_width()).append('x').append(w.get_height())
                            .append('/').append(w.get_x()).append(',').append(w.get_y())
                            .append('\n');
                }
                if (w instanceof Container) {
                    WidgetModel[] children = ((Container) w).getChildren();
                    if (children != null) for (int i = children.length - 1; i >= 0; i--) {
                        if (children[i] != null) stack.add(new Object[]{ children[i], depth + 1 });
                    }
                }
            }
        } catch (Throwable error) {
            sb.append("DUMP_ERR ").append(error).append('\n');
        }
        return sb.toString();
    }

    private static String status() {
        CioIntent[] intents = service(CioDictionary.class).getCioIntentsByFilter(gridFilter());
        boolean inGrid = find(intents, INTENT) != null;
        return "STATUS owned=" + (entry != null && entry.isRegistered())
                + " grid=" + inGrid
                + " pluginPage=" + (pluginPage != null && pluginPage.isMounted());
    }

    private static final String[] OWN_VIEWS = { "PluginManager.View", "PluginManager.DockHome", "PluginManager.DockNotif" };

    /**
     * 热更新：attach 新 jar 后由新版代码清理旧版（旧 CIO 条目 + 旧页面/热区），再注册新条目。
     * 清理不依赖旧版本实例的静态字段，直接按 Intent 名和 View 名在 HMI 里找，所以跨版本可用。
     */
    private static String reload(String jar) {
        if (pluginPage != null) { try { pluginPage.close(); } catch (Throwable ignored) {} pluginPage = null; }
        int closed = closeOwnViews();
        int unreg = unregisterOwnEntries();
        entry = null;
        if (find(service(CioDictionary.class).getCioIntents(ACTION), INTENT) != null)
            throw new IllegalStateException("Old entry still registered");
        String result = install(jar);
        log("HOT_RELOAD closedViews=" + closed + " unregistered=" + unreg + " result=" + result);
        return result;
    }

    /** 从 CIO 字典里找同名 Intent 并注销（旧版 agent 的静态 entry 在新类加载器里拿不到）。 */
    private static int unregisterOwnEntries() {
        int n = 0;
        CioIntent[] intents = service(CioDictionary.class).getCioIntents(ACTION);
        if (intents != null) for (CioIntent in : intents) {
            if (in == null || !INTENT.equals(in.getCioIntentName())) continue;
            if (in instanceof ContentInformationObject) {
                try {
                    ContentInformationObject cio = (ContentInformationObject) in;
                    if (cio.isRegistered()) { cio.unregister(); n++; }
                } catch (Throwable error) {
                    log("HOT_UNREG_ERR " + error);
                }
            }
        }
        return n;
    }

    /** 把上一版留在 ScreenAreaStage 上的页面/热区摘掉（按控件名识别，不依赖旧类）。 */
    private static int closeOwnViews() {
        int n = 0;
        try {
            Container st = stage();
            WidgetModel[] cur = st.getChildren();
            if (cur == null) return 0;
            List<WidgetModel> keep = new ArrayList<>();
            List<View> removed = new ArrayList<>();
            for (WidgetModel w : cur) {
                String name = w == null ? null : w.get_name();
                boolean own = false;
                for (String s : OWN_VIEWS) if (s.equals(name)) { own = true; break; }
                if (own) {
                    if (w instanceof View) removed.add((View) w);
                    n++;
                } else {
                    keep.add(w);
                }
            }
            if (n > 0) {
                for (View v : removed) { try { if (v.is_activated()) v.deActivate(); } catch (Throwable ignored) {} }
                st.setChildren(keep.toArray(new WidgetModel[0]));
                st.repaint();
                for (View v : removed) { try { v.deInit(); } catch (Throwable ignored) {} }
            }
        } catch (Throwable error) {
            log("HOT_VIEW_ERR " + error);
        }
        return n;
    }

    private static String cleanup() {
        if (pluginPage != null) { try { pluginPage.close(); } catch (Throwable ignored) {} pluginPage = null; }
        closeOwnViews();
        unregisterOwnEntries();
        if (entry != null) { try { if (entry.isRegistered()) entry.unregister(); } catch (Throwable ignored) {} }
        entry = null;
        if (find(service(CioDictionary.class).getCioIntents(ACTION), INTENT) != null)
            throw new IllegalStateException("Entry still registered");
        return "CLEAN menu=absent page=closed";
    }

    private static void openPluginPage() {
        startHomeKeyListener();
        // 页面已插入在系统浮层（通知/控制中心、泊车 OPS、弹窗）下面，不再隐藏整页让位，避免恢复时界面残影错乱。
        if (pluginPage != null) {
            if (pluginPage.isAttached()) return;
            pluginPage = null;
        }
        try {
            pluginPage = PluginPage.open(stage());
        } catch (Throwable error) {
            pluginPage = null;
            log("PLUGIN_PAGE_ERROR " + error);
        }
    }

    private static Container stage() {
        DesktopManager desktop = service(DesktopManager.class);
        if (!(desktop instanceof DesktopManagerImpl) || ((DesktopManagerImpl) desktop).getScreen() == null)
            throw new IllegalStateException("Original HMI desktop is not ready");
        Container stage = findNamed((Container) ((DesktopManagerImpl) desktop).getScreen(), "ScreenAreaStage", 6);
        if (stage == null || !stage.is_visible()) throw new IllegalStateException("Original ScreenAreaStage is not ready");
        return stage;
    }

    private static String gridFilter() {
        ConfigurationManager configuration = service(ConfigurationManager.class);
        String name = configuration.isFeatureFlagSet(667) ? "DefaultSkodaSimpleGridMenuOrder" : "DefaultSimpleGridMenuOrder";
        if (configuration.getAppDefinitionDataProvider() != null) {
            for (CioFilterData data : configuration.getAppDefinitionDataProvider().getCioFilters()) {
                if (name.equals(data.getCioFilterName()) && data.getMode() == 1
                        && ACTION.equals(data.getCioIntentClassNameRef()) && USAGE.equals(data.getUsage())) {
                    return name;
                }
            }
        }
        throw new IllegalStateException("Active grid does not support dynamic MenuAction entries");
    }

    private static CioIntent find(CioIntent[] intents, String name) {
        if (intents != null) {
            for (CioIntent intent : intents) if (name.equals(intent.getCioIntentName())) return intent;
        }
        return null;
    }

    static Container findNamed(Container container, String name, int depth) {
        if (name.equals(container.get_name())) return container;
        if (depth > 0 && container.getChildren() != null) {
            for (WidgetModel child : container.getChildren()) {
                if (!(child instanceof Container)) continue;
                Container found = findNamed((Container) child, name, depth - 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    static <T> T service(Class<T> type) {
        BundleContext context = ServiceManager.bundleContext;
        ServiceReference reference = context == null ? null : context.getServiceReference(type.getName());
        if (reference != null) {
            try {
                Object service = context.getService(reference);
                if (type.isInstance(service)) return (T) service;
            } finally {
                context.ungetService(reference);
            }
        }
        throw new IllegalStateException("Missing HMI service " + type.getSimpleName());
    }

    /** 插件目录，用于缓存上一份车辆快照（首屏先画缓存，再异步刷新）。 */
    static String baseDir() {
        return baseDir;
    }

    /** 用户点击图标的时间点，用于统计「点按 → 首帧」耗时。 */
    static long tapAtNanos;

    static void log(String message) {
        String line = "[VWHUB] " + (System.currentTimeMillis() % 1000000) + " " + message;
        try {
            Files.write(Paths.get("/tmp/vwhub-agent.log"), (line + "\n").getBytes(StandardCharsets.UTF_8),
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (Exception ignored) {
        }
    }

    static void later(Runnable runnable) {
        WORKERS.schedule(() -> {
            try {
                ((Invoker) service(FrameworkEventDispatcher.class)).invoke(runnable);
            } catch (Throwable error) {
                System.err.println("VWHUB DISPATCH_ERROR " + error);
            }
        }, 0, TimeUnit.MILLISECONDS);
    }
}