package com.cad.sketch;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * Pure-Java offline computer-vision sketch-to-CAD line detector.
 * Pipeline:
 *   1. Downscale to working resolution (max 480px)
 *   2. Grayscale + 3x3 box-blur denoising
 *   3. Sobel edge magnitude + gradient orientation
 *   4. Gradient-aligned Hough voting (fast + low false positives)
 *   5. Peak NMS + contiguous edge-run extraction with pen-gap bridging
 *   6. Duplicate/collinear merging
 *   7. Optional orthogonalization (straighten hand-drawn walls) + corner endpoint clustering
 *   8. Emits structured LINE tool invocations (never a static raster overlay)
 */
public class OfflineJavaCvDetector implements SketchDetector {

    private static final class RawSeg {
        double x1, y1, x2, y2;
        double confidence;

        RawSeg(double x1, double y1, double x2, double y2, double confidence) {
            this.x1 = x1; this.y1 = y1; this.x2 = x2; this.y2 = y2;
            this.confidence = confidence;
        }

        double len() { return Math.hypot(x2 - x1, y2 - y1); }
        double angleDeg() {
            double a = Math.toDegrees(Math.atan2(y2 - y1, x2 - x1));
            if (a < 0) a += 180.0;
            return a;
        }
    }

    @Override
    public String name() {
        return "Offline Java CV (Sobel + Gradient Hough)";
    }

    @Override
    public String mode() {
        return "offline_cv";
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public String statusDetail() {
        return "Ready — runs 100% locally in Java 21 with zero API keys.";
    }

    @Override
    public DetectionResult detect(BufferedImage src, DetectionOptions opts) {
        long t0 = System.nanoTime();
        if (opts == null) opts = new DetectionOptions();

        DetectionResult res = new DetectionResult();
        res.detectorName = name();
        res.mode = mode();
        res.imageWidth = src.getWidth();
        res.imageHeight = src.getHeight();

        // 1. Scale working image cleanly
        int maxDim = 480;
        double scale = Math.min(1.0, (double) maxDim / Math.max(src.getWidth(), src.getHeight()));
        int w = Math.max(32, (int) Math.round(src.getWidth() * scale));
        int h = Math.max(32, (int) Math.round(src.getHeight() * scale));
        BufferedImage work = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g2 = work.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g2.setColor(Color.WHITE);
        g2.fillRect(0, 0, w, h);
        g2.drawImage(src, 0, 0, w, h, null);
        g2.dispose();

        // 2. Grayscale + 3x3 blur
        double[] gray = new double[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int rgb = work.getRGB(x, y);
                int r = (rgb >> 16) & 0xff;
                int g = (rgb >> 8) & 0xff;
                int b = rgb & 0xff;
                gray[y * w + x] = 0.299 * r + 0.587 * g + 0.114 * b;
            }
        }
        double[] smooth = new double[w * h];
        for (int y = 1; y < h - 1; y++) {
            for (int x = 1; x < w - 1; x++) {
                double sum = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    int row = (y + dy) * w;
                    sum += gray[row + x - 1] + gray[row + x] + gray[row + x + 1];
                }
                smooth[y * w + x] = sum / 9.0;
            }
        }

        // 3. Sobel magnitude & direction
        double[] mag = new double[w * h];
        double[] gradAngle = new double[w * h];
        int thresh = Math.max(12, Math.min(180, opts.edgeThreshold));
        List<int[]> edgePts = new ArrayList<>(4096);
        byte[] isEdge = new byte[w * h];

        for (int y = 2; y < h - 2; y++) {
            for (int x = 2; x < w - 2; x++) {
                double gx =
                        -smooth[(y - 1) * w + (x - 1)] + smooth[(y - 1) * w + (x + 1)]
                        - 2 * smooth[y * w + (x - 1)] + 2 * smooth[y * w + (x + 1)]
                        - smooth[(y + 1) * w + (x - 1)] + smooth[(y + 1) * w + (x + 1)];
                double gy =
                        -smooth[(y - 1) * w + (x - 1)] - 2 * smooth[(y - 1) * w + x] - smooth[(y - 1) * w + (x + 1)]
                        + smooth[(y + 1) * w + (x - 1)] + 2 * smooth[(y + 1) * w + x] + smooth[(y + 1) * w + (x + 1)];
                double m = Math.hypot(gx, gy) * 0.25;
                int idx = y * w + x;
                mag[idx] = m;
                if (m >= thresh) {
                    isEdge[idx] = 1;
                    // Normal angle (theta in [0, 180) degrees) matches Hough normal directly
                    double a = Math.toDegrees(Math.atan2(gy, gx));
                    if (a < 0) a += 180.0;
                    if (a >= 180.0) a -= 180.0;
                    gradAngle[idx] = a;
                    edgePts.add(new int[]{x, y});
                }
            }
        }
        res.edgePixelsFound = edgePts.size();
        if (edgePts.isEmpty()) {
            res.note = "No strong edges found. Try lowering the edge threshold or using higher contrast.";
            res.processMs = (System.nanoTime() - t0) / 1_000_000.0;
            return res;
        }

        // 4. Gradient-aligned Hough accumulator (theta step = 1 deg, rho step = 2 px)
        int nTheta = 180;
        double diag = Math.hypot(w, h);
        double rhoStep = 2.0;
        int nRho = (int) Math.ceil((2.0 * diag) / rhoStep) + 2;
        int[] acc = new int[nTheta * nRho];
        double[] cosT = new double[nTheta];
        double[] sinT = new double[nTheta];
        for (int t = 0; t < nTheta; t++) {
            double rad = Math.toRadians(t);
            cosT[t] = Math.cos(rad);
            sinT[t] = Math.sin(rad);
        }

        for (int[] p : edgePts) {
            int x = p[0], y = p[1];
            int centerT = (int) Math.round(gradAngle[y * w + x]) % nTheta;
            // Vote in a narrow angular window around gradient normal (+-4 deg)
            for (int dt = -4; dt <= 4; dt++) {
                int t = (centerT + dt + nTheta) % nTheta;
                double rho = x * cosT[t] + y * sinT[t];
                int rIdx = (int) Math.round((rho + diag) / rhoStep);
                if (rIdx >= 0 && rIdx < nRho) {
                    acc[t * nRho + rIdx]++;
                }
            }
        }

        // 5. Peak detection with NMS
        int minVotes = Math.max(18, (int) (Math.min(w, h) * 0.08));
        List<int[]> peaks = new ArrayList<>();
        for (int t = 0; t < nTheta; t++) {
            for (int r = 0; r < nRho; r++) {
                int v = acc[t * nRho + r];
                if (v < minVotes) continue;
                boolean isMax = true;
                for (int dt = -4; dt <= 4 && isMax; dt++) {
                    int nt = (t + dt + nTheta) % nTheta;
                    for (int dr = -4; dr <= 4; dr++) {
                        int nr = r + dr;
                        if (nr < 0 || nr >= nRho || (dt == 0 && dr == 0)) continue;
                        int nv = acc[nt * nRho + nr];
                        if (nv > v || (nv == v && (nt < t || (nt == t && nr < r)))) {
                            isMax = false;
                            break;
                        }
                    }
                }
                if (isMax) {
                    peaks.add(new int[]{t, r, v});
                }
            }
        }
        peaks.sort((a, b) -> Integer.compare(b[2], a[2]));

        // 6. Extract contiguous line segments along top peaks (with pen-gap bridging)
        int maxPeaks = Math.min(peaks.size(), 90);
        double minSegLen = Math.max(14.0, opts.minLineLengthPx * scale);
        int maxGapPx = 9;
        double distTol = 3.0;
        List<RawSeg> extracted = new ArrayList<>();

        for (int pi = 0; pi < maxPeaks; pi++) {
            int[] pk = peaks.get(pi);
            int t = pk[0];
            double rho = pk[1] * rhoStep - diag;
            double ct = cosT[t], st = sinT[t];
            // Tangent direction along the line
            double tx = -st, ty = ct;

            List<double[]> onLine = new ArrayList<>();
            for (int[] p : edgePts) {
                int x = p[0], y = p[1];
                double d = Math.abs(x * ct + y * st - rho);
                if (d <= distTol) {
                    double ga = gradAngle[y * w + x];
                    double adiff = Math.abs(ga - t);
                    if (adiff > 90) adiff = 180 - adiff;
                    if (adiff <= 18.0) {
                        double s = x * tx + y * ty;
                        onLine.add(new double[]{s, x, y});
                    }
                }
            }
            if (onLine.size() < 10) continue;
            onLine.sort(Comparator.comparingDouble(a -> a[0]));

            int runStart = 0;
            for (int i = 1; i <= onLine.size(); i++) {
                boolean breakRun = (i == onLine.size()) || (onLine.get(i)[0] - onLine.get(i - 1)[0] > maxGapPx);
                if (breakRun) {
                    double[] a = onLine.get(runStart);
                    double[] b = onLine.get(i - 1);
                    double runLen = b[0] - a[0];
                    int supportCount = i - runStart;
                    if (runLen >= minSegLen && supportCount >= 8) {
                        // Project endpoints cleanly onto the Hough line
                        double sx1 = a[0] * tx + rho * ct;
                        double sy1 = a[0] * ty + rho * st;
                        double sx2 = b[0] * tx + rho * ct;
                        double sy2 = b[0] * ty + rho * st;
                        // Confidence combines edge support density + relative length
                        double density = Math.min(1.0, supportCount / Math.max(12.0, runLen * 1.15));
                        double conf = Math.min(0.98, Math.max(0.45, 0.48 + density * 0.48));
                        extracted.add(new RawSeg(sx1, sy1, sx2, sy2, conf));
                    }
                    runStart = i;
                }
            }
        }

        // 7. Merge overlapping / collinear duplicate segments (e.g. double edges on thick pen strokes!)
        List<RawSeg> merged = mergeCollinear(extracted, 6.5, 8.5);

        // 8. Optional orthogonalization (straighten near-0 / 90 deg walls)
        if (opts.orthogonalize) {
            double tol = Math.max(1.0, Math.min(20.0, opts.orthoToleranceDeg));
            for (RawSeg s : merged) {
                double ang = s.angleDeg();
                if (ang <= tol || ang >= 180.0 - tol) {
                    double my = (s.y1 + s.y2) * 0.5;
                    s.y1 = my;
                    s.y2 = my;
                } else if (Math.abs(ang - 90.0) <= tol) {
                    double mx = (s.x1 + s.x2) * 0.5;
                    s.x1 = mx;
                    s.x2 = mx;
                }
            }
        }

        // 9. Optional endpoint clustering to snap hand-drawn corners together cleanly
        if (opts.snapCorners) {
            snapNearbyEndpoints(merged, Math.max(4.0, opts.cornerSnapPx * scale));
        }

        // Keep strongest segments up to maxLines
        merged.sort((a, b) -> Double.compare(b.len() * b.confidence, a.len() * a.confidence));
        if (merged.size() > opts.maxLines) {
            merged = new ArrayList<>(merged.subList(0, opts.maxLines));
        }

        // Convert to CAD world coords (+Y upward) & normalized 0..1 image coords
        double worldW = Math.max(40.0, opts.targetWorldWidth);
        double worldH = worldW * ((double) h / w);
        for (RawSeg s : merged) {
            if (s.len() < 8.0) continue;
            double nx1 = clamp01(s.x1 / w), ny1 = clamp01(s.y1 / h);
            double nx2 = clamp01(s.x2 / w), ny2 = clamp01(s.y2 / h);
            double wx1 = round2(nx1 * worldW);
            double wy1 = round2((1.0 - ny1) * worldH);
            double wx2 = round2(nx2 * worldW);
            double wy2 = round2((1.0 - ny2) * worldH);
            res.invocations.add(new ToolInvocation(wx1, wy1, wx2, wy2, nx1, ny1, nx2, ny2, round2(s.confidence)));
        }

        res.note = "Detected " + res.invocations.size() + " LINE tool invocations from "
                + res.edgePixelsFound + " edge pixels (offline Java CV).";
        res.processMs = (System.nanoTime() - t0) / 1_000_000.0;
        return res;
    }

    private static List<RawSeg> mergeCollinear(List<RawSeg> input, double angleTolDeg, double perpDistTol) {
        List<RawSeg> sorted = new ArrayList<>(input);
        sorted.sort((a, b) -> Double.compare(b.len(), a.len()));
        List<RawSeg> out = new ArrayList<>();

        for (RawSeg cand : sorted) {
            boolean mergedIntoExisting = false;
            for (RawSeg ex : out) {
                double ad = Math.abs(cand.angleDeg() - ex.angleDeg());
                if (ad > 90) ad = 180 - ad;
                if (ad > angleTolDeg) continue;

                // Measure perpendicular distance from candidate endpoints to existing line
                double exLen = ex.len();
                if (exLen < 1e-6) continue;
                double ux = (ex.x2 - ex.x1) / exLen;
                double uy = (ex.y2 - ex.y1) / exLen;
                double d1 = Math.abs((cand.x1 - ex.x1) * (-uy) + (cand.y1 - ex.y1) * ux);
                double d2 = Math.abs((cand.x2 - ex.x1) * (-uy) + (cand.y2 - ex.y1) * ux);
                if (d1 > perpDistTol || d2 > perpDistTol) continue;

                // Check longitudinal overlap (with tiny gap tolerance of 10px)
                double p1 = (cand.x1 - ex.x1) * ux + (cand.y1 - ex.y1) * uy;
                double p2 = (cand.x2 - ex.x1) * ux + (cand.y2 - ex.y1) * uy;
                double cMin = Math.min(p1, p2);
                double cMax = Math.max(p1, p2);
                if (cMax >= -10.0 && cMin <= exLen + 10.0) {
                    double nMin = Math.min(0.0, cMin);
                    double nMax = Math.max(exLen, cMax);
                    // Average perpendicular offset slightly for stability
                    double avgOffset = ((cand.x1 - ex.x1) * (-uy) + (cand.y1 - ex.y1) * ux
                            + (cand.x2 - ex.x1) * (-uy) + (cand.y2 - ex.y1) * ux) * 0.25;
                    double ox = ex.x1 + (-uy) * avgOffset;
                    double oy = ex.y1 + ux * avgOffset;
                    ex.x1 = ox + ux * nMin;
                    ex.y1 = oy + uy * nMin;
                    ex.x2 = ox + ux * nMax;
                    ex.y2 = oy + uy * nMax;
                    ex.confidence = Math.min(0.98, Math.max(ex.confidence, cand.confidence) + 0.03);
                    mergedIntoExisting = true;
                    break;
                }
            }
            if (!mergedIntoExisting) {
                out.add(cand);
            }
        }
        return out;
    }

    private static void snapNearbyEndpoints(List<RawSeg> segs, double radius) {
        if (segs.isEmpty()) return;
        // Collect endpoint references [segIdx, endIdx (0 or 1)]
        int n = segs.size() * 2;
        double[] xs = new double[n];
        double[] ys = new double[n];
        boolean[] visited = new boolean[n];
        for (int i = 0; i < segs.size(); i++) {
            RawSeg s = segs.get(i);
            xs[2 * i] = s.x1; ys[2 * i] = s.y1;
            xs[2 * i + 1] = s.x2; ys[2 * i + 1] = s.y2;
        }
        for (int i = 0; i < n; i++) {
            if (visited[i]) continue;
            List<Integer> cluster = new ArrayList<>();
            cluster.add(i);
            visited[i] = true;
            double sx = xs[i], sy = ys[i];
            for (int j = i + 1; j < n; j++) {
                if (visited[j]) continue;
                if (Math.hypot(xs[j] - sx / cluster.size(), ys[j] - sy / cluster.size()) <= radius) {
                    cluster.add(j);
                    visited[j] = true;
                    sx += xs[j];
                    sy += ys[j];
                }
            }
            if (cluster.size() >= 2) {
                double cx = sx / cluster.size();
                double cy = sy / cluster.size();
                for (int idx : cluster) {
                    RawSeg seg = segs.get(idx / 2);
                    if (idx % 2 == 0) {
                        seg.x1 = cx; seg.y1 = cy;
                    } else {
                        seg.x2 = cx; seg.y2 = cy;
                    }
                }
            }
        }
    }

    /**
     * Generates a synthetic hand-drawn architectural floorplan sketch PNG so users
     * can test Sketch-to-CAD immediately even without uploading a photograph.
     */
    public static byte[] generateSampleSketchPng() {
        int w = 480, h = 340;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        // Warm off-white drafting notebook paper background
        g.setColor(new Color(246, 244, 238));
        g.fillRect(0, 0, w, h);

        // Very faint paper texture dots (tests denoising!)
        Random rng = new Random(17);
        g.setColor(new Color(224, 220, 212));
        for (int i = 0; i < 450; i++) {
            g.fillRect(rng.nextInt(w), rng.nextInt(h), 1, 1);
        }

        // Hand-drawn dark charcoal ink strokes with slight human wobble
        g.setColor(new Color(32, 36, 44));
        g.setStroke(new BasicStroke(3.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));

        // Outer room rectangle (slightly skewed!)
        drawWobblyLine(g, rng, 64, 58, 412, 62);
        drawWobblyLine(g, rng, 414, 60, 410, 282);
        drawWobblyLine(g, rng, 412, 284, 66, 279);
        drawWobblyLine(g, rng, 65, 281, 63, 59);

        // Interior vertical & horizontal partitions
        drawWobblyLine(g, rng, 218, 60, 221, 215);
        drawWobblyLine(g, rng, 220, 174, 411, 176);
        drawWobblyLine(g, rng, 65, 198, 178, 200);

        // Diagonal truss / skylight bay inside bottom-right room
        drawWobblyLine(g, rng, 260, 205, 378, 256);
        drawWobblyLine(g, rng, 260, 256, 378, 205);

        // Small desk box in top-left room
        drawWobblyLine(g, rng, 98, 96, 176, 98);
        drawWobblyLine(g, rng, 176, 98, 175, 146);
        drawWobblyLine(g, rng, 175, 146, 97, 144);
        drawWobblyLine(g, rng, 97, 144, 98, 96);

        g.dispose();
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            ImageIO.write(img, "png", baos);
            return baos.toByteArray();
        } catch (Exception e) {
            throw new RuntimeException("Failed to generate sample sketch", e);
        }
    }

    private static void drawWobblyLine(Graphics2D g, Random rng, double x1, double y1, double x2, double y2) {
        int segs = 10;
        double px = x1, py = y1;
        for (int i = 1; i <= segs; i++) {
            double t = (double) i / segs;
            double jx = (i == segs) ? 0 : (rng.nextDouble() - 0.5) * 1.8;
            double jy = (i == segs) ? 0 : (rng.nextDouble() - 0.5) * 1.8;
            double nx = x1 + (x2 - x1) * t + jx;
            double ny = y1 + (y2 - y1) * t + jy;
            g.drawLine((int) Math.round(px), (int) Math.round(py), (int) Math.round(nx), (int) Math.round(ny));
            px = nx; py = ny;
        }
    }

    private static double clamp01(double v) {
        return Math.max(0.0, Math.min(1.0, v));
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
