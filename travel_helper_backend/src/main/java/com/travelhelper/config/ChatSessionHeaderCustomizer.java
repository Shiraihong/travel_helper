package com.travelhelper.config;

import java.util.HashMap;
import java.util.Map;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.stereotype.Component;

/**
 * 给 OpenAI 兼容请求补传输层头（目前是 OpenCode Go 的 x-opencode-session）。
 *
 * <p>聊天主链路和异步偏好抽取都复用它，避免两处各写一份。
 */
@Component
public class ChatSessionHeaderCustomizer {

    private final ChatModel chatModel;
    private final ChatSessionProperties properties;

    public ChatSessionHeaderCustomizer(ChatModel chatModel, ChatSessionProperties properties) {
        this.chatModel = chatModel;
        this.properties = properties;
    }

    public ChatClient.ChatClientRequestSpec apply(ChatClient.ChatClientRequestSpec spec, String sessionId) {
        if (!properties.isSessionHeaderEnabled() || sessionId == null || sessionId.isBlank()) {
            return spec;
        }

        ChatOptions defaults = chatModel.getDefaultOptions();
        OpenAiChatOptions options = defaults instanceof OpenAiChatOptions openAiOptions
                ? OpenAiChatOptions.fromOptions(openAiOptions)
                : OpenAiChatOptions.builder().build();

        Map<String, String> headers = new HashMap<>();
        if (options.getHttpHeaders() != null) {
            headers.putAll(options.getHttpHeaders());
        }
        headers.put(properties.getSessionHeaderName(), sessionId);
        // OpenCode 建议客户端标识自己，而不是用通用的 Java/HTTP 客户端 UA
        headers.putIfAbsent("User-Agent", "travel-helper/1.0");
        options.setHttpHeaders(headers);

        return spec.options(options);
    }
}
