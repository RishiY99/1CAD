package com.cad.sketch;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/**
 * Pluggable interface for Sketch-to-CAD detectors.
 * Default: OfflineJavaCvDetector (zero API keys, pure Java CV).
 * Optional hook: VisionLlmSketchDetector (activated when VISION_LLM_API_KEY is configured).
 */
public interface SketchDetector {
    final class DetectionOptions {
        public int edgeThreshold = 42;        // 15..120
        public int minLineLengthPx = 22;      // minimum pixel length of extracted segment
        public boolean orthogonalize = true;  // snap near-horizontal / vertical hand lines
        public double orthoToleranceDeg = 9.0;
        public boolean snapCorners = true;    // cluster nearby endpoints to close gaps
        public double cornerSnapPx = 14.0;
        public double targetWorldWidth = 240.0;
        public int maxLines = 120;
    }

    final class ToolInvocation {
        public String tool = "line"; // invokes the dynamic LINE tool module
        public double x1;
        public double y1;
        public double x2;
        public double y2;
        // Normalized image-space coords (0..1) for crisp preview overlay on the original photo
        public double nx1;
        public double ny1;
        public double nx2;
        public double ny2;
        public double confidence;
        public String linetype = "CONTINUOUS";
        public String layerId = "SKETCH";

        public ToolInvocation() {}

        public ToolInvocation(double x1, double y1, double x2, double y2,
                              double nx1, double ny1, double nx2, double ny2,
                              double confidence) {
            this.x1 = x1; this.y1 = y1; this.x2 = x2; this.y2 = y2;
            this.nx1 = nx1; this.ny1 = ny1; this.nx2 = nx2; this.ny2 = ny2;
            this.confidence = confidence;
        }
    }

    final class DetectionResult {
        public String detectorName;
        public String mode; // "offline_cv" | "vision_llm"
        public boolean fallbackUsed;
        public String note;
        public int imageWidth;
        public int imageHeight;
        public int edgePixelsFound;
        public double processMs;
        public List<ToolInvocation> invocations = new ArrayList<>();
    }

    String name();
    String mode();
    boolean isAvailable();
    String statusDetail();
    DetectionResult detect(BufferedImage image, DetectionOptions options);
}
