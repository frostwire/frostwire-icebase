package com.frostwire.icebase;

import java.io.*;
import java.util.*;

final class Anr {
    static String reason(String description) {
        if (description==null) return "other";
        String s = description.substring(0,Math.min(1024,description.length())).toLowerCase(Locale.ROOT);
        if (s.contains("foreground service") || s.contains("foregroundservice") || s.contains("startforeground("))
            return "foreground_service";
        if (s.contains("input dispatch")) return "input";
        if (s.contains("broadcast")) return "broadcast";
        if (s.contains("contentprovider") || s.contains("content provider")) return "content_provider";
        if (s.contains("service")) return "service";
        return "other";
    }

    static StackTraceElement[] read(InputStream stream) {
        List<StackTraceElement> frames = new ArrayList<>();
        if (stream!=null) try (InputStream input = new BufferedInputStream(stream,4096)) {
            boolean main = false;
            StringBuilder line = new StringBuilder();
            for (int i=0;i<262144 && frames.size()<64;i++) {
                int b = input.read();
                if (b<0) break;
                if (b!='\n') {
                    if (line.length()<2048) line.append((char)b);
                    continue;
                }
                String s = line.toString().trim();
                line.setLength(0);
                if (!main) {
                    if (s.startsWith("\"main\" ")) main = true;
                } else if (s.startsWith("\"") || s.startsWith("-----") || s.isEmpty()) break;
                else if (s.startsWith("at ")) {
                    StackTraceElement f = frame(s);
                    if (f!=null) frames.add(f);
                }
            }
        } catch (IOException ignored) {}
        return frames.toArray(new StackTraceElement[0]);
    }

    private static StackTraceElement frame(String line) {
        int open = line.indexOf('('), dot = line.lastIndexOf('.',open);
        if (dot<=3 || !line.endsWith(")")) return null;
        String type = line.substring(3,dot), method = line.substring(dot+1,open);
        String source = line.substring(open+1,line.length()-1);
        int colon = source.lastIndexOf(':'), number = -1;
        if (colon>=0) {
            try { number = Integer.parseInt(source.substring(colon+1)); }
            catch (NumberFormatException ignored) {}
            source = source.substring(0,colon);
        }
        StackTraceElement frame = new StackTraceElement(type,method,Wire.mapFile(source),number);
        return Wire.valid(frame) ? frame : null;
    }
}
