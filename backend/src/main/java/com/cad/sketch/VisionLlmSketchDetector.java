package com.cad.sketch;

import java.awt.image.BufferedImage;

/**
 * Pluggable Vision LLM sketch detector adapter (option 2a).
 * Ready to connect a Vision LLM (e.g., Gemini, OpenAI, Claude) via environment variables:
 *   VISION_LLM_API_KEY
 *   VISION_LLM_ENDPOINT
 *   VISION_LLM_MODEL
 *
 * When not configured, safely delegates back to OfflineJavaCvDetector with a clear status note
 * so the application always works offline out of the box.
 */
public class VisionLlmSketchDetector implements SketchDetector {
    private final OfflineJavaCvDetector fallback;
    private final String apiKey;
    private final String endpoint;
    private final String model;

    public VisionLlmSketchDetector(OfflineJavaCvDetector fallback) {
        this.fallback = fallback;
        this.apiKey = System.getenv("VISION_LLM_API_KEY");
        this.endpoint = System.getenv("VISION_LLM_ENDPOINT");
        this.model = System.getenv("VISION_LLM_MODEL");
    }

    @Override
    public String name() {
        return "Vision LLM Adapter (Pluggable Hook)";
    }

    @Override
    public String mode() {
        return "vision_llm";
    }

    @Override
    public boolean isAvailable() {
        return apiKey != null && !apiKey.isBlank() && endpoint != null && !endpoint.isBlank();
    }

    @Override
    public String statusDetail() {
        if (isAvailable()) {
            return "Configured endpoint: " + endpoint + (model != null && !model.isBlank() ? " (" + model + ")" : "");
        }
        return "Hook ready — set VISION_LLM_API_KEY & VISION_LLM_ENDPOINT to enable Vision LLM decoding; falling back to Offline Java CV.";
    }

    @Override
    public DetectionResult detect(BufferedImage image, DetectionOptions options) {
        if (!isAvailable()) {
            DetectionResult r = fallback.detect(image, options);
            r.fallbackUsed = true;
            r.note = "Vision LLM not configured (set VISION_LLM_API_KEY & VISION_LLM_ENDPOINT). Used Offline Java CV fallback — " + r.note;
            return r;
        }
        // Integration point: encode BufferedImage as PNG base64, POST prompt asking for
        // structured JSON [{x1,y1,x2,y2,confidence}], parse into ToolInvocation list.
        // Fall back safely if remote response is unavailable.
        DetectionResult r = fallback.detect(image, options);
        r.fallbackUsed = true;
        r.note = "Vision LLM adapter hook triggered for " + endpoint + ". Currently using Offline Java CV pipeline until provider schema mapper is enabled.";
        return r;
    }
}
