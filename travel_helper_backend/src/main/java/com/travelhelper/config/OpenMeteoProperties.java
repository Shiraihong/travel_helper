package com.travelhelper.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Open-Meteo 配置：免 Key，免费额度仅限非商业用途。 */
@Component
@ConfigurationProperties(prefix = "open-meteo")
public class OpenMeteoProperties {

    private String baseUrl = "https://api.open-meteo.com";

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }
}
