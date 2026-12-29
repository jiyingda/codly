package com.jiyingda.codly.config;

import com.alibaba.fastjson.JSONObject;
import java.net.URI;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** OpenAI 兼容网关使用独立的地址和凭证，缺少配置时不回退到其他服务。 */
public record GatewaySettings(String name, String baseURL, String apiKey, String model,
                              List<String> availableModels, String reasoningEffort, boolean setCacheKey) {
    public static GatewaySettings parse(JSONObject values) {
        if (values == null) throw new IllegalArgumentException("请配置 openai-compatible 网关。");
        String base = normalizeBase(values.getString("baseURL"));
        String key = required(values, "apiKey");
        String model = required(values, "model");
        String name = values.getString("name");
        String effort = values.getString("reasoningEffort");
        if (effort == null || effort.isBlank()) effort = "high";
        if (!Set.of("none", "low", "high", "max").contains(effort))
            throw new IllegalArgumentException("网关思考强度必须为 none、low、high 或 max。");
        if (values.get("setCacheKey") != null && !(values.get("setCacheKey") instanceof Boolean))
            throw new IllegalArgumentException("setCacheKey 必须为布尔值。");
        var models = new LinkedHashSet<String>();
        models.add(model);
        if (values.get("availableModels") != null) {
            if (!(values.get("availableModels") instanceof List<?> list))
                throw new IllegalArgumentException("网关可选模型必须为数组。");
            for (Object item : list) {
                if (!(item instanceof String id) || id.isBlank())
                    throw new IllegalArgumentException("网关模型 ID 必须为非空字符串。");
                models.add(id.strip());
            }
        }
        return new GatewaySettings(name == null || name.isBlank() ? "OpenAI 兼容网关" : name.strip(),
                base, key, model, List.copyOf(models), effort, values.getBooleanValue("setCacheKey"));
    }

    private static String required(JSONObject values, String field) {
        if (!(values.get(field) instanceof String value) || value.isBlank())
            throw new IllegalArgumentException("请填写网关 " + field + "。");
        return value.strip();
    }

    public static String normalizeBase(String value) {
        try {
            String base = value == null ? "" : value.strip().replaceFirst("/+$", "");
            URI uri = URI.create(base);
            if (uri.getHost() == null || !Set.of("https", "http").contains(uri.getScheme())
                    || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null)
                throw new IllegalArgumentException();
            return base.endsWith("/chat/completions") ? base.substring(0, base.length() - "/chat/completions".length()) : base;
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("请填写有效的 HTTP/HTTPS Base URL，不含账号、查询参数或片段。");
        }
    }

    @Override public String toString() { return name + " (" + model + ")"; }
}
