package vwhub;

import de.vw.mib.graphics.drawable.DrawableManager;
import de.vw.mib.graphics.drawable.image.ImageDrawable;
import de.vw.mib.graphics.image.BufferImage;
import de.vw.mib.graphics.image.ImageFormat;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 圆角矩形纹理缓存：每个形状只发一次 ImageDrawable.draw()，角部按解析覆盖率做 1px 抗锯齿，
 * 既保留车机原生那种细腻小圆角，又不把 draw call 拉高到几百条。
 */
final class RoundRectCache {
    private static final AtomicInteger IDS = new AtomicInteger(10_000_000);
    private final Map<String, ImageDrawable> cache = new HashMap<String, ImageDrawable>();
    private DrawableManager manager;

    void draw(DrawableManager dm, int x, int y, int w, int h, int radius, int cr, int cg, int cb) throws Exception {
        if (w <= 0 || h <= 0) return;
        if (manager != dm) {
            clear();
            manager = dm;
        }
        int rad = Math.max(0, Math.min(radius, Math.min(w, h) / 2));
        String key = w + "x" + h + "r" + rad + "c" + cr + "_" + cg + "_" + cb;
        ImageDrawable image = cache.get(key);
        if (image == null) {
            byte[] px = new byte[w * h * 4];
            double hw = w / 2.0, hh = h / 2.0;
            int p = 0;
            for (int yy = 0; yy < h; yy++) {
                double py = yy + 0.5;
                for (int xx = 0; xx < w; xx++, p += 4) {
                    double qx = Math.abs(xx + 0.5 - hw) - (hw - rad);
                    double qy = Math.abs(py - hh) - (hh - rad);
                    double outside = Math.sqrt(Math.max(qx, 0) * Math.max(qx, 0) + Math.max(qy, 0) * Math.max(qy, 0));
                    double d = Math.min(Math.max(qx, qy), 0) + outside - rad;
                    double cov = 0.5 - d;
                    int a = cov <= 0 ? 0 : (cov >= 1 ? 255 : (int) Math.round(cov * 255));
                    px[p] = (byte) cr;
                    px[p + 1] = (byte) cg;
                    px[p + 2] = (byte) cb;
                    px[p + 3] = (byte) a;
                }
            }
            image = dm.createImageDrawable();
            if (image == null) return;
            BufferImage bi = new BufferImage(IDS.getAndIncrement(), ByteBuffer.wrap(px), ImageFormat.COLOR_RGBA8, w, h);
            image.setImage(bi);
            image.setSourceX(0);
            image.setSourceY(0);
            image.setSourceWidth(w);
            image.setSourceHeight(h);
            cache.put(key, image);
        }
        image.setDestinationX(x);
        image.setDestinationY(y);
        image.setDestinationWidth(w);
        image.setDestinationHeight(h);
        image.draw();
    }

    void clear() {
        for (ImageDrawable d : cache.values()) {
            try { d.dispose(); } catch (Throwable ignored) {}
        }
        cache.clear();
    }
}