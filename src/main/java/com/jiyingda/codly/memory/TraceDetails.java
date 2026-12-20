package com.jiyingda.codly.memory;

import com.alibaba.fastjson.JSONObject;
import com.jiyingda.codly.core.TraceEvent;

/** 同一会话的连续大请求一般只追加了少数消息，复用上一条的相同前后缀。 */
final class TraceDetails {
    private String previous = "";
    private static final int MAX_DETAIL = 16 * 1024 * 1024;

    private boolean eligible(TraceEvent.Kind kind, TraceEvent.Phase phase, String text) {
        return kind == TraceEvent.Kind.MODEL_REQUEST && phase == TraceEvent.Phase.START
                && text != null && text.length() >= 4096 && text.length() <= MAX_DETAIL;
    }

    void write(JSONObject node, TraceEvent event) {
        String text = event.detail();
        if (eligible(event.kind(), event.phase(), text)) {
            int limit = Math.min(previous.length(), text.length());
            int prefix = 0;
            while (prefix < limit && previous.charAt(prefix) == text.charAt(prefix)) prefix++;
            if (prefix > 0 && Character.isHighSurrogate(text.charAt(prefix - 1))) prefix--;
            int suffix = 0;
            while (suffix < limit - prefix && previous.charAt(previous.length() - 1 - suffix)
                    == text.charAt(text.length() - 1 - suffix)) suffix++;
            if (suffix > 0 && Character.isLowSurrogate(text.charAt(text.length() - suffix))) suffix--;
            previous = text;
            if (prefix + suffix >= 1024) {
                node.put("prefix", prefix);
                node.put("suffix", suffix);
                text = text.substring(prefix, text.length() - suffix);
            }
        }
        node.put("detail", text);
    }

    String read(JSONObject node, TraceEvent.Kind kind, TraceEvent.Phase phase) {
        String text = node.getString("detail");
        if (node.containsKey("prefix")) {
            int prefix = node.getIntValue("prefix");
            int suffix = node.getIntValue("suffix");
            if (prefix < 0 || suffix < 0 || (long) prefix + suffix > previous.length()
                    || prefix + suffix + (long) text.length() > MAX_DETAIL) throw new IllegalArgumentException("轨迹引用无效");
            text = previous.substring(0, prefix) + text + previous.substring(previous.length() - suffix);
        }
        if (eligible(kind, phase, text)) previous = text;
        return text;
    }
}
