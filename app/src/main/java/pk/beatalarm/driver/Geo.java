package pk.beatalarm.driver;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** A beat (Polygon / MultiPolygon, GeoJSON order [lng, lat]) and the maths to see where a point is relative to it. */
final class Geo {
    static final String[] DIR = {"شمال", "شمال مشرق", "مشرق", "جنوب مشرق", "جنوب", "جنوب مغرب", "مغرب", "شمال مغرب"};

    static final class Result {
        boolean inside;
        double out;      // metres outside the beat (0 when inside)
        double edge;     // metres to the beat edge when inside
        double npLat, npLng; // nearest point on the beat edge
        String dir = "";     // direction (Urdu) from the phone to that nearest point
    }

    final double[][][][] polys; // polygon -> ring -> point -> {lng, lat}
    final double minLat, maxLat, minLng, maxLng;

    private Geo(double[][][][] p) {
        polys = p;
        double a = 1e9, b = -1e9, c = 1e9, d = -1e9;
        for (double[][][] rings : p) {
            for (double[][] ring : rings) {
                for (double[] pt : ring) {
                    if (pt[0] < a) a = pt[0];
                    if (pt[0] > b) b = pt[0];
                    if (pt[1] < c) c = pt[1];
                    if (pt[1] > d) d = pt[1];
                }
            }
        }
        minLng = a; maxLng = b; minLat = c; maxLat = d;
    }

    static Geo parse(String json) throws JSONException {
        JSONObject g = new JSONObject(json);
        JSONArray c = g.getJSONArray("coordinates");
        JSONArray polys = g.getString("type").equals("Polygon") ? new JSONArray().put(c) : c;
        double[][][][] out = new double[polys.length()][][][];
        for (int i = 0; i < polys.length(); i++) {
            JSONArray rings = polys.getJSONArray(i);
            out[i] = new double[rings.length()][][];
            for (int r = 0; r < rings.length(); r++) {
                JSONArray ring = rings.getJSONArray(r);
                out[i][r] = new double[ring.length()][2];
                for (int k = 0; k < ring.length(); k++) {
                    JSONArray pt = ring.getJSONArray(k);
                    out[i][r][k][0] = pt.getDouble(0);
                    out[i][r][k][1] = pt.getDouble(1);
                }
            }
        }
        return new Geo(out);
    }

    Result where(double lat, double lng) {
        final double my = 110540.0;
        double k = Math.cos(Math.toRadians(lat)) * 111320.0, X = lng * k, Y = lat * my;
        double bestD = 1e18, npLat = lat, npLng = lng;
        boolean inside = false;
        for (double[][][] rings : polys) {
            boolean inOuter = false;
            for (int ri = 0; ri < rings.length; ri++) {
                double[][] ring = rings[ri];
                boolean c = false;
                for (int i = 0, j = ring.length - 1; i < ring.length; j = i++) {
                    double xi = ring[i][0] * k, yi = ring[i][1] * my, xj = ring[j][0] * k, yj = ring[j][1] * my;
                    if ((yi > Y) != (yj > Y) && X < (xj - xi) * (Y - yi) / (yj - yi) + xi) c = !c;
                    double dx = xj - xi, dy = yj - yi, l2 = dx * dx + dy * dy;
                    double t = l2 > 0 ? Math.max(0, Math.min(1, ((X - xi) * dx + (Y - yi) * dy) / l2)) : 0;
                    double px = xi + t * dx, py = yi + t * dy, d = Math.hypot(X - px, Y - py);
                    if (d < bestD) { bestD = d; npLat = py / my; npLng = px / k; }
                }
                if (ri == 0) inOuter = c; else if (c) inOuter = false; // inside a hole = outside
            }
            if (inOuter) inside = true;
        }
        Result r = new Result();
        r.inside = inside;
        r.out = inside ? 0 : bestD;
        r.edge = inside ? bestD : 0;
        r.npLat = npLat;
        r.npLng = npLng;
        double br = (Math.toDegrees(Math.atan2((npLng - lng) * k, (npLat - lat) * my)) + 360) % 360;
        r.dir = DIR[(int) Math.round(br / 45) % 8];
        return r;
    }
}
