package com.jiyingda.codly.desktop;

import com.alibaba.fastjson.JSON;
import com.jiyingda.codly.config.Config;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** 独立探测，不经过会话、工具、请求日志或长期记忆。 */
final class ModelProbe {
    record Result(String field, String message) {}
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(20, TimeUnit.SECONDS).build();
    private final Call call;

    ModelProbe(String provider, String key, String url, String model) {
        if (Config.PROVIDER_GATEWAY.equals(provider))
            url = com.jiyingda.codly.config.GatewaySettings.normalizeBase(url) + "/chat/completions";
        boolean deep = Config.PROVIDER_DEEPSEEK.equals(provider);
        if (url.isBlank()) url = deep ? Config.DEFAULT_API_URL_DEEPSEEK : Config.DEFAULT_API_URL_QWEN;
        if (model.isBlank() && deep) model = Config.DEFAULT_DEEPSEEK_MODEL;
        if (key.isBlank() || model.isBlank()) throw new IllegalArgumentException();
        String payload = JSON.toJSONString(Map.of("model", model, "stream", false, "max_tokens", 32,
                "messages", List.of(Map.of("role", "user", "content", "Reply OK"))));
        var endpoint = java.net.URI.create(url);
        if (endpoint.getHost() == null || endpoint.getUserInfo() != null) throw new IllegalArgumentException();
        Request request = new Request.Builder().url(url).header("Authorization", "Bearer " + key)
                .post(RequestBody.create(payload, MediaType.get("application/json; charset=utf-8"))).build();
        call = CLIENT.newCall(request);
    }

    void cancel() { call.cancel(); }

    Result run() {
        try (Response response = call.execute()) {
            int code = response.code();
            if (!response.isSuccessful()) {
                return switch (code) {
                    case 401, 403 -> new Result("key", "鉴权失败，请检查 API Key 和模型权限。");
                    case 400, 422 -> new Result("model", "请求被拒绝，请检查模型名称和接口兼容性。");
                    case 429 -> new Result(null, "请求受限，请检查额度或稍后重试。");
                    case 404 -> new Result("url", "未找到接口或模型，请核对 API URL 和模型名称。");
                    default -> new Result("url", "服务返回 HTTP " + code + "，请检查地址和服务状态。");
                };
            }
            var data = JSON.parseObject(response.peekBody(65536).string());
            var choices = data.getJSONArray("choices");
            var message = choices.getJSONObject(0).getJSONObject("message");
            if (message != null && (hasText(message.get("content")) || hasText(message.get("reasoning_content")))) {
                return new Result(null, "模型连接成功，当前表单尚未保存。");
            }
        } catch (IOException e) {
            return new Result("url", "连接失败或超时，请检查网络和 API URL。");
        } catch (RuntimeException ignored) {
            // 服务端可能回显认证值，不展示原始响应或解析异常。
        }
        return new Result("url", "响应不符合聊天补全接口格式，请检查 API URL。");
    }

    private static boolean hasText(Object value) {
        return value instanceof String text && !text.isBlank();
    }
}
