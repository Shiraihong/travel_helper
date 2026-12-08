package com.travelhelper.tools;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.travelhelper.config.AmapProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * 高德地图工具：中国大陆的 POI 搜索 / 地理编码 / 逆地理编码。
 *
 * <p>高德只覆盖中国大陆；海外地点（东京、浅草寺）请让模型改用 {@code search} 联网搜索。
 * 返回坐标统一为 GCJ-02。
 */
@Component
public class AmapTools {

    private static final Logger log = LoggerFactory.getLogger(AmapTools.class);

    private static final String NO_KEY_MESSAGE = "未配置高德 Web 服务 Key（AMAP_KEY），无法查询地图。";
    private static final String FALLBACK_MESSAGE = "地图服务暂不可用，请稍后再试。";
    private static final String OVERSEAS_HINT =
            "高德地图仅覆盖中国大陆，海外地点（如东京、浅草寺）请使用 search（联网搜索）工具。";

    private final AmapProperties properties;
    private final RestClient restClient;

    public AmapTools(AmapProperties properties,
                     @Qualifier("amapRestClient") RestClient restClient) {
        this.properties = properties;
        this.restClient = restClient;
    }

    @Tool(description = "查询中国大陆的地点/POI（名称、地址、GCJ-02 坐标），如故宫、宽窄巷子；"
            + "高德仅覆盖中国大陆，海外地点请用 search 联网搜索。")
    public String searchPlace(
            @ToolParam(description = "地点关键词，如 故宫、宽窄巷子") String keyword,
            @ToolParam(description = "可选，城市名，如 北京、成都；不传则全国搜索", required = false)
            String city) {
        if (keyword == null || keyword.isBlank()) {
            return "请提供要查询的地点名称。";
        }
        if (!hasKey()) {
            return NO_KEY_MESSAGE;
        }

        try {
            AmapPlaceResponse response = restClient.get()
                    .uri(uriBuilder -> {
                        uriBuilder.path("/v3/place/text")
                                .queryParam("keywords", keyword)
                                .queryParam("offset", 5)
                                .queryParam("page", 1)
                                .queryParam("extensions", "base")
                                .queryParam("key", properties.getKey().trim());
                        if (hasText(city)) {
                            uriBuilder.queryParam("city", city.trim());
                        }
                        return uriBuilder.build();
                    })
                    .retrieve()
                    .body(AmapPlaceResponse.class);

            if (response == null) {
                return FALLBACK_MESSAGE;
            }
            if (!"1".equals(response.status())) {
                return failure(response.info(), response.infocode());
            }
            if (response.pois() == null || response.pois().isEmpty()) {
                return "未找到与「" + keyword + "」相关的地点。" + OVERSEAS_HINT;
            }
            return formatPlaces(response.pois());
        }
        catch (Exception e) {
            log.warn("高德地点检索失败：{}", e.toString());
            return FALLBACK_MESSAGE;
        }
    }

    @Tool(description = "把中国大陆的结构化地址解析成 GCJ-02 坐标，"
            + "如 北京市东城区景山前街4号。")
    public String geocodeAddress(
            @ToolParam(description = "结构化地址，如 北京市东城区景山前街4号") String address,
            @ToolParam(description = "可选，城市名，如 北京", required = false) String city) {
        if (address == null || address.isBlank()) {
            return "请提供要解析的地址。";
        }
        if (!hasKey()) {
            return NO_KEY_MESSAGE;
        }

        try {
            AmapGeocodeResponse response = restClient.get()
                    .uri(uriBuilder -> {
                        uriBuilder.path("/v3/geocode/geo")
                                .queryParam("address", address)
                                .queryParam("key", properties.getKey().trim());
                        if (hasText(city)) {
                            uriBuilder.queryParam("city", city.trim());
                        }
                        return uriBuilder.build();
                    })
                    .retrieve()
                    .body(AmapGeocodeResponse.class);

            if (response == null) {
                return FALLBACK_MESSAGE;
            }
            if (!"1".equals(response.status())) {
                return failure(response.info(), response.infocode());
            }
            if (response.geocodes() == null || response.geocodes().isEmpty()) {
                return "未找到地址「" + address + "」。" + OVERSEAS_HINT;
            }
            return formatGeocodes(response.geocodes());
        }
        catch (Exception e) {
            log.warn("高德地理编码失败：{}", e.toString());
            return FALLBACK_MESSAGE;
        }
    }

    @Tool(description = "把中国大陆的 GCJ-02 坐标解析成地址。")
    public String reverseGeocode(
            @ToolParam(description = "经度，GCJ-02，如 116.397") double longitude,
            @ToolParam(description = "纬度，GCJ-02，如 39.918") double latitude) {
        if (!hasKey()) {
            return NO_KEY_MESSAGE;
        }

        try {
            JsonNode root = restClient.get()
                    .uri(uriBuilder -> uriBuilder.path("/v3/geocode/regeo")
                            .queryParam("location", longitude + "," + latitude)
                            .queryParam("key", properties.getKey().trim())
                            .build())
                    .retrieve()
                    .body(JsonNode.class);

            if (root == null) {
                return FALLBACK_MESSAGE;
            }
            if (!"1".equals(root.path("status").asText())) {
                return failure(root.path("info").asText(), root.path("infocode").asText());
            }

            JsonNode regeocode = root.path("regeocode");
            String formattedAddress = regeocode.path("formatted_address").asText("");
            if (!hasText(formattedAddress)) {
                return "未找到该坐标对应的地址。";
            }

            JsonNode component = regeocode.path("addressComponent");
            StringBuilder sb = new StringBuilder("坐标解析结果（GCJ-02）：\n");
            sb.append("地址：").append(formattedAddress).append("\n");
            String region = joinRegion(
                    component.path("province").asText(""),
                    component.path("city").asText(""),
                    component.path("district").asText(""),
                    component.path("township").asText(""));
            if (hasText(region)) {
                sb.append("行政区：").append(region).append("\n");
            }
            sb.append("数据来源：高德地图");
            return sb.toString();
        }
        catch (Exception e) {
            log.warn("高德逆地理编码失败：{}", e.toString());
            return FALLBACK_MESSAGE;
        }
    }

    private String formatPlaces(List<AmapPoi> pois) {
        StringBuilder sb = new StringBuilder("高德地图找到 ")
                .append(pois.size()).append(" 个地点（GCJ-02）：\n");
        int index = 1;
        for (AmapPoi poi : pois) {
            if (index > 5) {
                break;
            }
            sb.append(index++).append(". ").append(text(poi.name())).append("\n");
            if (hasText(poi.address())) {
                sb.append("   地址：").append(poi.address()).append("\n");
            }
            if (hasText(poi.location())) {
                sb.append("   坐标：").append(poi.location()).append("\n");
            }
            if (hasText(poi.type())) {
                sb.append("   类型：").append(poi.type()).append("\n");
            }
        }
        sb.append("数据来源：高德地图");
        return sb.toString();
    }

    private String formatGeocodes(List<AmapGeocode> geocodes) {
        StringBuilder sb = new StringBuilder("地址解析结果（GCJ-02）：\n");
        int index = 1;
        for (AmapGeocode geocode : geocodes) {
            if (index > 3) {
                break;
            }
            sb.append(index++).append(". ").append(text(geocode.formatted_address())).append("\n");
            if (hasText(geocode.location())) {
                sb.append("   坐标：").append(geocode.location()).append("\n");
            }
            String region = joinRegion(geocode.province(), geocode.city(), geocode.district(), null);
            if (hasText(region)) {
                sb.append("   行政区：").append(region).append("\n");
            }
            if (hasText(geocode.level())) {
                sb.append("   精度：").append(geocode.level()).append("\n");
            }
        }
        sb.append("数据来源：高德地图");
        return sb.toString();
    }

    private String joinRegion(String province, String city, String district, String township) {
        StringBuilder sb = new StringBuilder();
        for (String part : new String[]{province, city, district, township}) {
            if (!hasText(part) || (sb.length() > 0 && sb.toString().contains(part))) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("/");
            }
            sb.append(part);
        }
        return sb.toString();
    }

    private boolean hasKey() {
        return properties.getKey() != null && !properties.getKey().isBlank();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String text(String value) {
        return value == null ? "未命名地点" : value;
    }

    private static String failure(String info, String infocode) {
        String message = hasText(info) ? info : "未知错误";
        return "高德地图查询失败：" + message
                + (hasText(infocode) ? "（" + infocode + "）" : "");
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AmapPlaceResponse(String status, String info, String infocode, String count,
                             List<AmapPoi> pois) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AmapPoi(String name, String address, String location, String type, String tel,
                   String cityname, String adname) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AmapGeocodeResponse(String status, String info, String infocode, String count,
                               List<AmapGeocode> geocodes) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AmapGeocode(String formatted_address, String province, String city, String district,
                       String location, String level) {
    }
}
