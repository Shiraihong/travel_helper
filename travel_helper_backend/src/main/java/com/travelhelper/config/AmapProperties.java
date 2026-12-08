package com.travelhelper.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** 高德 Web 服务配置：国内 POI / 地理编码，需要 AMAP_KEY。 */
@Component
@ConfigurationProperties(prefix = "amap")
public class AmapProperties {

    private String key;

    private String baseUrl = "https://restapi.amap.com";

    public String getKey() {
        return key;
    }

    public void setKey(String key) {
        this.key = key;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }
}
