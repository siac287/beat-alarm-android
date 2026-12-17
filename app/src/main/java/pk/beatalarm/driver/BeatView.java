package pk.beatalarm.driver;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** Draws the beat outline, the driver's phone (blue), the rickshaw tracker (orange) and a red line back to the beat. */
class BeatView extends View {
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG),
            dot = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float d;

    BeatView(Context c) {
        super(c);
        d = c.getResources().getDisplayMetrics().density;
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0x330A7A3D);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(3 * d);
        stroke.setColor(0xFF0A7A3D);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(3 * d);
        line.setColor(0xFFC0392B);
        line.setPathEffect(new DashPathEffect(new float[]{14 * d, 10 * d}, 0));
        setBackgroundColor(0xFFEEF5F0);
    }

    @Override
    protected void onDraw(Canvas cv) {
        Geo g = TrackService.geo;
        if (g == null) return;
        boolean me = TrackService.hasMe, tr = !Double.isNaN(TrackService.trLat);
        double minLat = g.minLat, maxLat = g.maxLat, minLng = g.minLng, maxLng = g.maxLng;
        if (me) { minLat = Math.min(minLat, TrackService.meLat); maxLat = Math.max(maxLat, TrackService.meLat);
                  minLng = Math.min(minLng, TrackService.meLng); maxLng = Math.max(maxLng, TrackService.meLng); }
        if (tr) { minLat = Math.min(minLat, TrackService.trLat); maxLat = Math.max(maxLat, TrackService.trLat);
                  minLng = Math.min(minLng, TrackService.trLng); maxLng = Math.max(maxLng, TrackService.trLng); }
        double midLat = (minLat + maxLat) / 2, kx = Math.cos(Math.toRadians(midLat)) * 111320.0, ky = 110540.0;
        double spanX = Math.max(1, (maxLng - minLng) * kx), spanY = Math.max(1, (maxLat - minLat) * ky);
        float pad = 24 * d, w = getWidth() - 2 * pad, h = getHeight() - 2 * pad;
        double s = Math.min(w / spanX, h / spanY);
        double ox = pad + (w - spanX * s) / 2, oy = pad + (h - spanY * s) / 2;

        Path p = new Path();
        p.setFillType(Path.FillType.EVEN_ODD);
        for (double[][][] rings : g.polys) {
            for (double[][] ring : rings) {
                for (int i = 0; i < ring.length; i++) {
                    float x = (float) (ox + (ring[i][0] - minLng) * kx * s), y = (float) (oy + (maxLat - ring[i][1]) * ky * s);
                    if (i == 0) p.moveTo(x, y); else p.lineTo(x, y);
                }
                p.close();
            }
        }
        cv.drawPath(p, fill);
        cv.drawPath(p, stroke);

        Geo.Result r = TrackService.where;
        if (me && r != null && !r.inside && r.out > 5) {
            Path l = new Path();
            l.moveTo(px(TrackService.meLng, ox, minLng, kx, s), py(TrackService.meLat, oy, maxLat, ky, s));
            l.lineTo(px(r.npLng, ox, minLng, kx, s), py(r.npLat, oy, maxLat, ky, s));
            cv.drawPath(l, line);
        }
        if (tr) {
            dot.setStyle(Paint.Style.FILL);
            dot.setColor(0xFFF0A020);
            cv.drawCircle(px(TrackService.trLng, ox, minLng, kx, s), py(TrackService.trLat, oy, maxLat, ky, s), 8 * d, dot);
        }
        if (me) {
            float x = px(TrackService.meLng, ox, minLng, kx, s), y = py(TrackService.meLat, oy, maxLat, ky, s);
            dot.setStyle(Paint.Style.FILL);
            dot.setColor(0x440B5FFF);
            cv.drawCircle(x, y, 17 * d, dot);
            dot.setColor(0xFFFFFFFF);
            cv.drawCircle(x, y, 10 * d, dot);
            dot.setColor(0xFF0B5FFF);
            cv.drawCircle(x, y, 7.5f * d, dot);
        }
    }

    private static float px(double lng, double ox, double minLng, double kx, double s) { return (float) (ox + (lng - minLng) * kx * s); }
    private static float py(double lat, double oy, double maxLat, double ky, double s) { return (float) (oy + (maxLat - lat) * ky * s); }
}
