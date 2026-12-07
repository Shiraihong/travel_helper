package com.travelhelper.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 聊天后异步抽取偏好的开关。
 *
 * <p>打开后，每轮聊天会额外调用一次模型做抽取，异步执行，不影响聊天响应时间。
 * 测试环境在 src/test/resources/application.properties 里默认关闭。
 */
@Component
@ConfigurationProperties(prefix = "travel-helper.preference.extract-from-chat")
public class PreferenceExtractionProperties {

    private boolean enabled = true;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}
