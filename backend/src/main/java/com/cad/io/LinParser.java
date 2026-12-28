package com.cad.io;

import com.cad.model.LineType;

import java.util.*;

/**
 * Parser for AutoCAD .lin linetype definition files.
 * Example format:
 *   *DASHDOT,Dash dot __ . __ . __ . __
 *   A,12.7,-6.35,0,-6.35
 */
public final class LinParser {
    private LinParser() {}

    public static Map<String, LineType> defaultLineTypes() {
        Map<String, LineType> map = new LinkedHashMap<>();
        map.put("CONTINUOUS", new LineType("CONTINUOUS", "Solid line __________________", new double[0], false));
        map.put("DASHED", new LineType("DASHED", "Dashed __ __ __ __ __ __", new double[]{12.0, -6.0}, false));
        map.put("HIDDEN", new LineType("HIDDEN", "Hidden _ _ _ _ _ _ _ _", new double[]{6.0, -3.5}, false));
        map.put("CENTER", new LineType("CENTER", "Center ____ _ ____ _ ____", new double[]{18.0, -4.0, 4.0, -4.0}, false));
        map.put("DASHDOT", new LineType("DASHDOT", "Dash dot __ . __ . __ .", new double[]{12.0, -4.5, 0.0, -4.5}, false));
        map.put("DOTTED", new LineType("DOTTED", "Dotted . . . . . . . .", new double[]{0.0, -5.0}, false));
        map.put("PHANTOM", new LineType("PHANTOM", "Phantom _____ _ _ _____", new double[]{22.0, -4.0, 4.0, -4.0, 4.0, -4.0}, false));
        map.put("BORDER", new LineType("BORDER", "Border __ __ . __ __ .", new double[]{12.0, -4.0, 12.0, -4.0, 0.0, -4.0}, false));
        return map;
    }

    public static List<LineType> parse(String content) {
        List<LineType> result = new ArrayList<>();
        if (content == null || content.isBlank()) return result;

        String[] lines = content.split("\\r?\\n");
        String currentName = null;
        String currentDesc = "";

        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith(";")) continue;

            if (line.startsWith("*")) {
                String header = line.substring(1).trim();
                int comma = header.indexOf(',');
                if (comma >= 0) {
                    currentName = header.substring(0, comma).trim().toUpperCase(Locale.US);
                    currentDesc = header.substring(comma + 1).trim();
                } else {
                    currentName = header.toUpperCase(Locale.US);
                    currentDesc = currentName;
                }
            } else if (currentName != null && (line.startsWith("A,") || line.startsWith("a,") || line.startsWith("S,") || line.startsWith("s,"))) {
                String[] tokens = line.substring(2).split(",");
                List<Double> values = new ArrayList<>();
                for (String tok : tokens) {
                    String t = tok.trim();
                    if (t.isEmpty() || t.startsWith("[")) continue; // ignore complex embedded text/shape specs cleanly
                    try {
                        values.add(Double.parseDouble(t));
                    } catch (NumberFormatException ignored) {}
                }
                double[] pattern = new double[values.size()];
                for (int i = 0; i < values.size(); i++) {
                    pattern[i] = values.get(i);
                }
                result.add(new LineType(currentName, currentDesc, pattern, true));
                currentName = null;
                currentDesc = "";
            }
        }
        return result;
    }
}
