package com.travelhelper.tools;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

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
import org.springframework.web.client.RestClientResponseException;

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
    private static final String QPS_MESSAGE = "地图服务请求过于频繁（QPS 超限），请稍后再试。";
    private static final String FREQUENT_MESSAGE = "高德地图访问过于频繁，请稍后再试。";
    private static final String DAILY_QUOTA_MESSAGE = "今日高德地图调用额度已用完，请明天再试。";
    private static final String OVERSEAS_HINT =
            "高德地图仅覆盖中国大陆，海外地点（如东京、浅草寺）请使用 search（联网搜索）工具。";

    /** QPS / 服务繁忙类错误：可以退避重试。 */
    private static final Set<String> RETRYABLE_QPS_CODES = Set.of(
            "10014", // QPS_HAS_EXCEEDED_THE_LIMIT
            "10015", // GATEWAY_TIMEOUT（单机 QPS 限流）
            "10016", // SERVER_IS_BUSY
            "10019", // CQPS_HAS_EXCEEDED_THE_LIMIT
            "10020", // CKQPS_HAS_EXCEEDED_THE_LIMIT
            "10021", // CUQPS_HAS_EXCEEDED_THE_LIMIT
            "10029"  // 某个 Key 的 QPS 超限
    );

    private static final int MAX_RETRIES = 2;
    private static final long RETRY_BASE_MS = 500;

    /** 泛词 → 高德 POI 类型码。 */
    private static final Set<String> FOOD_KEYWORDS = Set.of(
            "好吃的", "美食", "美食推荐", "餐厅", "饭店", "餐馆", "吃饭", "小吃", "吃的");
    private static final Set<String> SCENIC_KEYWORDS = Set.of(
            "景点", "风景", "好玩", "好玩的地方", "旅游景点", "景区");
    private static final Set<String> HOTEL_KEYWORDS = Set.of(
            "酒店", "住宿", "宾馆", "旅馆", "民宿");

    private final AmapProperties properties;
    private final RestClient restClient;

    public AmapTools(AmapProperties properties,
                     @Qualifier("amapRestClient") RestClient restClient) {
        this.properties = properties;
        this.restClient = restClient;
    }

    @Tool(description = "按关键字搜索中国大陆的地点/POI，返回前 3 条：名称、地址、类型、GCJ-02 坐标；"
            + "具体地点如故宫、宽窄巷子；泛词（好吃的/美食/景点/酒店）必须带 city；"
            + "高德仅覆盖中国大陆，海外地点（如浅草寺）请用 search 联网搜索。")
    public String searchPOI(
            @ToolParam(description = "地点关键词或泛词，如 故宫、宽窄巷子、好吃的、火锅") String keyword,
            @ToolParam(description = "可选，城市名/城市编码，如 北京、上海；泛词搜索时必填", required = false)
            String city) {
        if (keyword == null || keyword.isBlank()) {
            return "请提供要查询的地点关键词。";
        }
        if (!hasKey()) {
            return NO_KEY_MESSAGE;
        }

        String genericType = genericType(keyword);
        if (genericType != null && !hasText(city)) {
            return "「" + keyword.trim() + "」范围太广，请补充城市，例如「北京 " + keyword.trim() + "」。";
        }

        try {
            Map<String, String> params = new LinkedHashMap<>();
            if (genericType != null) {
                // 泛词不要用 keywords（高德会返回城市列表），改用 types 查分类
                params.put("types", genericType);
            } else {
                params.put("keywords", keyword.trim());
            }
            if (hasText(city)) {
                params.put("city", city.trim());
                // citylimit=true 才严格限制在指定城市内
                params.put("citylimit", "true");
            }
            params.put("offset", "3");
            params.put("page", "1");
            params.put("extensions", "base");

            AmapPlaceResponse response = getAmap("/v3/place/text", params, AmapPlaceResponse.class);
            if (response == null) {
                return FALLBACK_MESSAGE;
            }
            if (!"1".equals(response.status())) {
                return failure(response.info(), response.infocode());
            }
            if (response.pois() == null || response.pois().isEmpty()) {
                AmapSuggestion suggestion = response.suggestion();
                if (suggestion != null && suggestion.cities() != null && !suggestion.cities().isEmpty()) {
                    String cityNames = suggestion.cities().stream()
                            .limit(5)
                            .map(AmapCityHint::name)
                            .filter(AmapTools::hasText)
                            .reduce((a, b) -> a + "、" + b)
                            .orElse("北京、上海");
                    return "「" + keyword.trim() + "」在多个城市有结果，请补充城市：" + cityNames + "。";
                }
                return "未找到与「" + keyword + "」相关的地点。" + OVERSEAS_HINT;
            }
            return formatPoiSearch(response.pois());
        }
        catch (RestClientResponseException e) {
            if (isRateLimitStatus(e.getStatusCode().value())) {
                return QPS_MESSAGE;
            }
            log.warn("高德 POI 搜索失败：{}", e.toString());
            return FALLBACK_MESSAGE;
        }
        catch (Exception e) {
            log.warn("高德 POI 搜索失败：{}", e.toString());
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
            Map<String, String> params = new LinkedHashMap<>();
            params.put("address", address.trim());
            if (hasText(city)) {
                params.put("city", city.trim());
            }

            AmapGeocodeResponse response = getAmap("/v3/geocode/geo", params, AmapGeocodeResponse.class);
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
        catch (RestClientResponseException e) {
            if (isRateLimitStatus(e.getStatusCode().value())) {
                return QPS_MESSAGE;
            }
            log.warn("高德地理编码失败：{}", e.toString());
            return FALLBACK_MESSAGE;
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
            Map<String, String> params = new LinkedHashMap<>();
            params.put("location", longitude + "," + latitude);

            JsonNode root = getAmap("/v3/geocode/regeo", params, JsonNode.class);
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
        catch (RestClientResponseException e) {
            if (isRateLimitStatus(e.getStatusCode().value())) {
                return QPS_MESSAGE;
            }
            log.warn("高德逆地理编码失败：{}", e.toString());
            return FALLBACK_MESSAGE;
        }
        catch (Exception e) {
            log.warn("高德逆地理编码失败：{}", e.toString());
            return FALLBACK_MESSAGE;
        }
    }

    /**
     * 统一发高德 GET 请求：QPS/限流/服务繁忙时最多额外重试 {@link #MAX_RETRIES} 次，退避 500ms、1000ms。
     * 高德大多数错误是 HTTP 200 + JSON（status=0 / infocode），所以既要看响应体，也要兜底 HTTP 429/503。
     */
    private <T> T getAmap(String path, Map<String, String> params, Class<T> type) {
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            try {
                T response = restClient.get()
                        .uri(uriBuilder -> {
                            uriBuilder.path(path);
                            params.forEach((k, v) -> uriBuilder.queryParam(k, v));
                            uriBuilder.queryParam("key", properties.getKey().trim());
                            return uriBuilder.build();
                        })
                        .retrieve()
                        .body(type);

                if (attempt < MAX_RETRIES && isRateLimitResponse(response)) {
                    log.warn("高德接口限流（{}），第 {}/{} 次重试", path, attempt + 1, MAX_RETRIES);
                    sleepQuietly(RETRY_BASE_MS * (attempt + 1));
                    continue;
                }
                return response;
            }
            catch (RestClientResponseException e) {
                if (attempt < MAX_RETRIES && isRateLimitStatus(e.getStatusCode().value())) {
                    log.warn("高德接口 HTTP {}（限流），第 {}/{} 次重试",
                            e.getStatusCode().value(), attempt + 1, MAX_RETRIES);
                    sleepQuietly(RETRY_BASE_MS * (attempt + 1));
                    continue;
                }
                throw e;
            }
        }
        return null;
    }

    private boolean isRateLimitResponse(Object response) {
        if (response instanceof AmapStatusResponse statusResponse) {
            return isRateLimitCode(statusResponse.infocode(), statusResponse.info());
        }
        if (response instanceof JsonNode node) {
            return isRateLimitCode(node.path("infocode").asText(""), node.path("info").asText(""));
        }
        return false;
    }

    private static boolean isRateLimitCode(String infocode, String info) {
        if (infocode != null && RETRYABLE_QPS_CODES.contains(infocode)) {
            return true;
        }
        if (info == null) {
            return false;
        }
        String upper = info.toUpperCase(Locale.ROOT);
        return upper.contains("QPS") || upper.contains("SERVER_IS_BUSY") || upper.contains("GATEWAY_TIMEOUT");
    }

    private boolean isRateLimitStatus(int status) {
        return status == 429 || status == 503;
    }

    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 泛词 → 高德 POI 类型码；不是泛词返回 null。 */
    private String genericType(String keyword) {
        String key = keyword.trim();
        if (FOOD_KEYWORDS.contains(key)) {
            return "050000"; // 餐饮服务
        }
        if (SCENIC_KEYWORDS.contains(key)) {
            return "110000"; // 风景名胜
        }
        if (HOTEL_KEYWORDS.contains(key)) {
            return "100000"; // 住宿服务
        }
        return null;
    }

    private String formatPoiSearch(List<AmapPoi> pois) {
        StringBuilder sb = new StringBuilder("高德地图找到 ")
                .append(Math.min(pois.size(), 3)).append(" 个地点（GCJ-02）：\n");
        int index = 1;
        for (AmapPoi poi : pois) {
            if (index > 3) {
                break;
            }
            sb.append(index++).append(". ").append(text(poi.name()))
                    .append("：").append(hasText(poi.address()) ? poi.address() : "地址未知")
                    .append("（").append(simpleType(poi.type())).append("）");
            if (hasText(poi.location())) {
                sb.append("｜坐标 ").append(poi.location());
            }
            sb.append("\n");
        }
        sb.append("数据来源：高德地图");
        return sb.toString();
    }

    /** 把高德的长类型串（风景名胜;公园广场;公园）收敛成「景点/餐厅/酒店/购物/交通」。 */
    private String simpleType(String type) {
        if (!hasText(type)) {
            return "地点";
        }
        if (type.contains("餐饮") || type.contains("餐厅") || type.contains("美食") || type.contains("小吃")) {
            return "餐厅";
        }
        if (type.contains("风景") || type.contains("景点") || type.contains("公园")
                || type.contains("博物馆") || type.contains("寺") || type.contains("庙")) {
            return "景点";
        }
        if (type.contains("酒店") || type.contains("住宿") || type.contains("宾馆")) {
            return "酒店";
        }
        if (type.contains("购物") || type.contains("商场")) {
            return "购物";
        }
        if (type.contains("交通") || type.contains("车站") || type.contains("机场")) {
            return "交通";
        }
        int semicolon = type.indexOf(';');
        return semicolon > 0 ? type.substring(0, semicolon) : type;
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
        if (isRateLimitCode(infocode, info)) {
            return QPS_MESSAGE;
        }
        if ("10004".equals(infocode)) {
            return FREQUENT_MESSAGE;
        }
        if ("10003".equals(infocode) || "10044".equals(infocode) || "10045".equals(infocode)) {
            return DAILY_QUOTA_MESSAGE;
        }
        if ("40000".equals(infocode) || "40003".equals(infocode)) {
            return "高德地图服务余额不足，请检查高德控制台。";
        }
        String message = hasText(info) ? info : "未知错误";
        return "高德地图查询失败：" + message
                + (hasText(infocode) ? "（" + infocode + "）" : "");
    }

    private interface AmapStatusResponse {
        String status();
        String info();
        String infocode();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AmapPlaceResponse(String status, String info, String infocode, String count,
                                    List<AmapPoi> pois, AmapSuggestion suggestion)
            implements AmapStatusResponse {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AmapSuggestion(List<String> keywords, List<AmapCityHint> cities) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AmapCityHint(String name, String num) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AmapPoi(String name, String address, String location, String type, String tel,
                          String cityname, String adname) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AmapGeocodeResponse(String status, String info, String infocode, String count,
                                      List<AmapGeocode> geocodes) implements AmapStatusResponse {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AmapGeocode(String formatted_address, String province, String city, String district,
                              String location, String level) {
    }
}
