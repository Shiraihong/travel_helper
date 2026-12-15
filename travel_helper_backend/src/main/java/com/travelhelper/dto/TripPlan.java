package com.travelhelper.dto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 结构化输出目标类型：一段行程（含景点、天气与 POI）。
 *
 * <p>模型通过 {@code ChatClient.entity(TripPlan.class)} 输出；天气与 POI 来自
 * WeatherTools / AmapTools（海外 POI 走 search）。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TripPlan(
        String destination,
        Integer days,
        List<String> attractions,
        List<WeatherInfo> weather,
        List<PoiInfo> pois
) {

    public TripPlan {
        attractions = attractions == null ? List.of() : attractions;
        weather = weather == null ? List.of() : weather;
        pois = pois == null ? List.of() : pois;
    }

    /** 一天的天气。 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WeatherInfo(
            String date,
            String weather,
            Double tempMin,
            Double tempMax,
            String wind
    ) {
    }

    /** 一个地点/POI；location 为「经度,纬度」，高德来源为 GCJ-02。 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PoiInfo(
            String name,
            String address,
            String type,
            String location
    ) {
    }
}
