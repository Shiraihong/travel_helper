package com.travelhelper.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Open-Meteo 配置：免 Key，免费额度仅限非商业用途。 */
@Component
@ConfigurationProperties(prefix = "open-meteo")
public class OpenMeteoProperties {

    private String baseUrl = "https://api.open-meteo.com";
    /** 地理编码是独立域名：预报在 api.open-meteo.com，城市搜索在 geocoding-api.open-meteo.com。 */
    private String geocodingBaseUrl = "https://geocoding-api.open-meteo.com";

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getGeocodingBaseUrl() {
        return geocodingBaseUrl;
    }

    public void setGeocodingBaseUrl(String geocodingBaseUrl) {
        this.geocodingBaseUrl = geocodingBaseUrl;
    }
}
