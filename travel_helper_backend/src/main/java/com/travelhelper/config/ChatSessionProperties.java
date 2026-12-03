package com.travelhelper.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 聊天网关的传输层配置。
 *
 * <p>OpenCode Go 的 Go 通道要求每个对话带一个稳定的 {@code x-opencode-session} 头，
 * 否则会返回 400 MissingSessionID。默认关闭，切到 {@code opencode} profile 时打开。
 */
@Component
@ConfigurationProperties(prefix = "travel-helper.chat")
public class ChatSessionProperties {

    /** 是否给模型请求附加会话头（OpenCode Go 的 Go 通道需要）。 */
    private boolean sessionHeaderEnabled = true;

    /** 会话头的名字；默认即 OpenCode Go 要求的 x-opencode-session。 */
    private String sessionHeaderName = "x-opencode-session";

    public boolean isSessionHeaderEnabled() {
        return sessionHeaderEnabled;
    }

    public void setSessionHeaderEnabled(boolean sessionHeaderEnabled) {
        this.sessionHeaderEnabled = sessionHeaderEnabled;
    }

    public String getSessionHeaderName() {
        return sessionHeaderName;
    }

    public void setSessionHeaderName(String sessionHeaderName) {
        this.sessionHeaderName = sessionHeaderName;
    }
}
