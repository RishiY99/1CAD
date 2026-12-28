package com.cad.io;

import com.cad.model.PointEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Parser for survey/CAD point files (.csv, .txt, .xyz, PNEZD).
 * Auto-detects comma, tab, semicolon, or whitespace delimiters and supports:
 *   - x,y
 *   - x,y,z
 *   - id,x,y,z,label (PNEZD-like)
 *   - x,y,z,label
 */
public final class PointFileParser {
    private PointFileParser() {}

    public static List<PointEntity> parse(String content, String layerId) {
        List<PointEntity> points = new ArrayList<>();
        if (content == null || content.isBlank()) return points;

        String targetLayer = (layerId == null || layerId.isBlank()) ? "POINTS" : layerId;
        String[] rows = content.split("\\r?\\n");
        int idx = 1;

        for (String raw : rows) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//") || line.startsWith(";")) continue;

            String[] parts = line.split("[,;\\t]+");
            if (parts.length == 1) {
                parts = line.split("\\s+");
            }
            if (parts.length < 2) continue;

            // Skip header row
            if (idx == 1 && !isNumeric(parts[0]) && parts.length >= 2 && !isNumeric(parts[1])) {
                continue;
            }

            try {
                double x, y, z = 0.0;
                String label;
                if (!isNumeric(parts[0]) && parts.length >= 3 && isNumeric(parts[1]) && isNumeric(parts[2])) {
                    // Format: ID/LABEL, X, Y, [Z], [DESC]
                    label = parts[0].trim();
                    x = Double.parseDouble(parts[1].trim());
                    y = Double.parseDouble(parts[2].trim());
                    if (parts.length >= 4 && isNumeric(parts[3])) z = Double.parseDouble(parts[3].trim());
                    if (parts.length >= 5 && !parts[4].trim().isEmpty()) label = label + " " + parts[4].trim();
                } else {
                    x = Double.parseDouble(parts[0].trim());
                    y = Double.parseDouble(parts[1].trim());
                    if (parts.length >= 3 && isNumeric(parts[2])) {
                        z = Double.parseDouble(parts[2].trim());
                        label = (parts.length >= 4 && !parts[3].trim().isEmpty()) ? parts[3].trim() : "PT-" + idx;
                    } else if (parts.length >= 3) {
                        label = parts[2].trim();
                    } else {
                        label = "PT-" + idx;
                    }
                }
                String id = "pt-" + UUID.randomUUID().toString().substring(0, 8);
                points.add(new PointEntity(id, x, y, z, label, targetLayer));
                idx++;
            } catch (NumberFormatException ignored) {
                // Skip malformed line without aborting the entire file
            }
        }
        return points;
    }

    private static boolean isNumeric(String s) {
        if (s == null || s.isBlank()) return false;
        try {
            Double.parseDouble(s.trim());
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
