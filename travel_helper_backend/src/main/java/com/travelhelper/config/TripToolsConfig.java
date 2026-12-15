package com.travelhelper.config;

import java.time.Duration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 天气 / 地图工具专用的 RestClient。
 *
 * <p>超时只作用在这两个客户端上，不影响 LLM 的 HTTP 客户端。
 */
@Configuration
public class TripToolsConfig {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);

    @Bean("amapRestClient")
    public RestClient amapRestClient(AmapProperties properties) {
        return RestClient.builder()
                .baseUrl(properties.getBaseUrl())
                .requestFactory(requestFactory())
                .build();
    }

    @Bean("openMeteoRestClient")
    public RestClient openMeteoRestClient(OpenMeteoProperties properties) {
        return RestClient.builder()
                .baseUrl(properties.getBaseUrl())
                .requestFactory(requestFactory())
                .build();
    }

    @Bean("openMeteoGeocodingRestClient")
    public RestClient openMeteoGeocodingRestClient(OpenMeteoProperties properties) {
        return RestClient.builder()
                .baseUrl(properties.getGeocodingBaseUrl())
                .requestFactory(requestFactory())
                .build();
    }

    private SimpleClientHttpRequestFactory requestFactory() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(REQUEST_TIMEOUT);
        factory.setReadTimeout(REQUEST_TIMEOUT);
        return factory;
    }
}
