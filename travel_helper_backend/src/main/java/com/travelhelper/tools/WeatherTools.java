package com.travelhelper.tools;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * 天气工具：Open-Meteo（免 Key，全球，免费额度仅限非商业用途）。
 *
 * <p>流程：城市名 → Geocoding API 转经纬度 → Forecast API 的 current_weather。
 * 中文城市名优先用 language=zh；海外城市建议传英文名（如 Tokyo）。
 */
@Component
public class WeatherTools {

    private static final Logger log = LoggerFactory.getLogger(WeatherTools.class);

    private static final String FALLBACK_MESSAGE = "天气服务暂不可用，请稍后再试。";

    private final RestClient restClient;
    private final RestClient geocodingRestClient;

    public WeatherTools(@Qualifier("openMeteoRestClient") RestClient restClient,
                        @Qualifier("openMeteoGeocodingRestClient") RestClient geocodingRestClient) {
        this.restClient = restClient;
        this.geocodingRestClient = geocodingRestClient;
    }

    @Tool(description = "查询城市天气（当前天气 + 未来 3 天预报），数据来自 Open-Meteo，免 Key；"
            + "支持中文城市名，海外城市建议用英文名；可写成「Tokyo, JP」带国家代码；"
            + "重名地点（如「朝阳」）会提示补充省份/城市。")
    public String getWeather(
            @ToolParam(description = "城市名，如 北京、Tokyo；可写成 Tokyo, JP") String city) {
        if (city == null || city.isBlank()) {
            return "请提供城市名，例如「北京」或「Tokyo」。";
        }

        CityQuery query = parseCity(city);
        try {
            // 第一步：地理编码，城市名 → 经纬度
            List<GeoResult> candidates = geocodeCandidates(query.name(), query.countryCode());
            GeoResult location = chooseConfident(candidates);
            if (location == null) {
                if (candidates.isEmpty()) {
                    return "未找到城市「" + query.name() + "」。请尝试更完整的名称、英文名（如 Tokyo），"
                            + "或写成「Tokyo, JP」补充国家代码。";
                }
                return ambiguousMessage(query.name(), candidates);
            }

            // 第二步：用经纬度查天气
            WeatherReport report = fetchForecast(location.latitude(), location.longitude());
            return format(location, report);
        }
        catch (Exception e) {
            // 工具永远不抛异常，避免打断模型的工具调用循环
            log.warn("Open-Meteo 天气查询失败：{}", e.toString());
            return FALLBACK_MESSAGE;
        }
    }

    @Tool(description = "按经纬度查询天气（WGS-84；当前天气 + 未来 3 天预报），"
            + "适合已知坐标，或先用地图工具查到坐标后再查天气。")
    public String getWeatherByCoordinates(
            @ToolParam(description = "纬度，WGS-84，如 35.7148") double latitude,
            @ToolParam(description = "经度，WGS-84，如 139.7967") double longitude,
            @ToolParam(description = "可选，地点名称，用于展示", required = false) String locationName) {
        try {
            WeatherReport report = fetchForecast(latitude, longitude);
            String name = (locationName == null || locationName.isBlank()) ? "该坐标" : locationName;
            GeoResult location = new GeoResult(name, latitude, longitude, null, null, null, null, null);
            return format(location, report);
        }
        catch (Exception e) {
            log.warn("Open-Meteo 坐标天气查询失败：{}", e.toString());
            return FALLBACK_MESSAGE;
        }
    }

    /** 支持「Tokyo, JP」这种写法：一个入参，内部拆出可选国家代码。 */
    private CityQuery parseCity(String city) {
        String trimmed = city.trim();
        int comma = Math.max(trimmed.lastIndexOf(','), trimmed.lastIndexOf('，'));
        if (comma > 0 && comma < trimmed.length() - 1) {
            String suffix = trimmed.substring(comma + 1).trim();
            if (suffix.matches("[A-Za-z]{2}")) {
                return new CityQuery(trimmed.substring(0, comma).trim(), suffix.toUpperCase(Locale.ROOT));
            }
        }
        return new CityQuery(trimmed, null);
    }

    /** 查候选城市：先按中文名，查不到再按英文名。 */
    private List<GeoResult> geocodeCandidates(String city, String countryCode) {
        List<GeoResult> results = search(city, countryCode, "zh");
        if (results.isEmpty()) {
            results = search(city, countryCode, "en");
        }
        return results.stream()
                .filter(r -> r.latitude() != null && r.longitude() != null)
                .sorted(rankComparator())
                .toList();
    }

    /**
     * 只有在足够确定时才返回一个候选；否则返回 null，让调用方反问用户。
     *
     * <p>判定规则：
     * <ul>
     *   <li>首都/一级行政区驻地（PPLC/PPLA）→ 确定；</li>
     *   <li>地级市（PPLA2）且人口 ≥ 10 万 → 确定；</li>
     *   <li>人口 ≥ 100 万，或人口是第二名的 5 倍以上 → 确定；</li>
     *   <li>候选都集中在同一个省、且是行政驻地 → 确定；</li>
     *   <li>否则视为重名，返回 null。</li>
     * </ul>
     */
    private GeoResult chooseConfident(List<GeoResult> candidates) {
        if (candidates.isEmpty()) {
            return null;
        }
        if (candidates.size() == 1) {
            return candidates.get(0);
        }

        GeoResult top = candidates.get(0);
        int rank = featureRank(top.feature_code());
        long population = top.population() == null ? 0L : top.population();

        if (rank >= 4) {
            return top;
        }
        if (rank == 3 && population >= 100_000) {
            return top;
        }
        if (population >= 1_000_000) {
            return top;
        }

        long secondPopulation = candidates.get(1).population() == null
                ? 0L
                : candidates.get(1).population();
        if (population > 0 && population >= Math.max(secondPopulation * 5, 100_000)) {
            return top;
        }

        long distinctProvinces = candidates.stream()
                .limit(5)
                .map(GeoResult::admin1)
                .filter(Objects::nonNull)
                .distinct()
                .count();
        if (distinctProvinces <= 1 && rank >= 2 && population >= 10_000) {
            return top;
        }

        return null;
    }

    /** 重名时列出前三个候选，让模型/用户补充省份或城市。 */
    private String ambiguousMessage(String name, List<GeoResult> candidates) {
        StringBuilder sb = new StringBuilder("「").append(name).append("」可能指多个地点：\n");
        int index = 1;
        for (GeoResult candidate : candidates) {
            if (index > 3) {
                break;
            }
            sb.append(index++).append(". ").append(candidate.name());
            if (hasText(candidate.admin1())) {
                sb.append("（").append(candidate.admin1()).append("）");
            }
            sb.append("\n");
        }
        sb.append("请补充省份/城市，例如「朝阳市」「北京市朝阳区」，或直接提供经纬度。");
        return sb.toString();
    }

    private Comparator<GeoResult> rankComparator() {
        return Comparator
                .comparingInt((GeoResult r) -> featureRank(r.feature_code()))
                .thenComparingLong(r -> r.population() == null ? 0L : r.population())
                .reversed();
    }

    /** GeoNames 地名类型：首都 > 一级行政区驻地 > 二级 > 普通地名。 */
    private int featureRank(String featureCode) {
        if (featureCode == null) {
            return 0;
        }
        return switch (featureCode) {
            case "PPLC" -> 5;
            case "PPLA" -> 4;
            case "PPLA2" -> 3;
            case "PPLA3", "PPLA4" -> 2;
            case "PPL" -> 1;
            default -> 0;
        };
    }

    private List<GeoResult> search(String city, String countryCode, String language) {
        OpenMeteoGeocodingResponse response = geocodingRestClient.get()
                .uri(uriBuilder -> {
                    uriBuilder.path("/v1/search")
                            .queryParam("name", city)
                            .queryParam("count", 10)
                            .queryParam("language", language)
                            .queryParam("format", "json");
                    if (countryCode != null && !countryCode.isBlank()) {
                        uriBuilder.queryParam("countryCode", countryCode.trim().toUpperCase());
                    }
                    return uriBuilder.build();
                })
                .retrieve()
                .body(OpenMeteoGeocodingResponse.class);

        return response == null || response.results() == null ? List.of() : response.results();
    }

    private WeatherReport fetchForecast(double latitude, double longitude) {
        OpenMeteoForecastResponse response = restClient.get()
                .uri(uriBuilder -> uriBuilder.path("/v1/forecast")
                        .queryParam("latitude", latitude)
                        .queryParam("longitude", longitude)
                        .queryParam("current_weather", true)
                        .queryParam("daily",
                                "weather_code,temperature_2m_max,temperature_2m_min,"
                                        + "precipitation_probability_max")
                        .queryParam("timezone", "auto")
                        .queryParam("forecast_days", 3)
                        .queryParam("temperature_unit", "celsius")
                        .queryParam("wind_speed_unit", "kmh")
                        .build())
                .retrieve()
                .body(OpenMeteoForecastResponse.class);

        if (response == null || response.current_weather() == null) {
            throw new IllegalStateException("empty forecast response");
        }
        return new WeatherReport(response.current_weather(), response.daily());
    }

    private String format(GeoResult location, WeatherReport report) {
        CurrentWeather current = report.currentWeather();
        String name = hasText(location.name()) ? location.name() : "该地点";

        StringBuilder sb = new StringBuilder();
        // 需求要求的“中文友好”首行，例如：东京当前天气：晴，25.0°C
        sb.append(name).append("当前天气：")
                .append(weatherText(current.weathercode()))
                .append("，").append(temp(current.temperature())).append("°C\n");

        List<String> adminParts = new ArrayList<>();
        if (hasText(location.admin1())) {
            adminParts.add(location.admin1());
        }
        if (hasText(location.country()) && !location.country().equals(location.admin1())) {
            adminParts.add(location.country());
        }
        if (!adminParts.isEmpty() || hasText(location.timezone())) {
            sb.append("位置：");
            if (!adminParts.isEmpty()) {
                sb.append(String.join("，", adminParts));
            }
            if (hasText(location.timezone())) {
                if (!adminParts.isEmpty()) {
                    sb.append("；");
                }
                sb.append("时区 ").append(location.timezone());
            }
            sb.append("\n");
        }

        sb.append("风速：")
                .append(current.windspeed() == null ? "--" : Math.round(current.windspeed()) + " km/h");
        if (current.winddirection() != null) {
            sb.append("，风向：").append(Math.round(current.winddirection())).append("°");
        }
        sb.append("\n");

        Daily daily = report.daily();
        if (daily != null && daily.time() != null && !daily.time().isEmpty()) {
            sb.append("未来 ").append(daily.time().size()).append(" 天：\n");
            for (int i = 0; i < daily.time().size(); i++) {
                sb.append("- ").append(daily.time().get(i)).append("：")
                        .append(range(at(daily.temperature_2m_min(), i), at(daily.temperature_2m_max(), i)))
                        .append("，").append(weatherText(at(daily.weather_code(), i)));
                Double precipitation = at(daily.precipitation_probability_max(), i);
                if (precipitation != null) {
                    sb.append("，降水概率 ").append(Math.round(precipitation)).append("%");
                }
                sb.append("\n");
            }
        }

        sb.append("数据来源：Open-Meteo（CC BY 4.0）");
        return sb.toString();
    }

    private String range(Double min, Double max) {
        if (min == null && max == null) {
            return "气温未知";
        }
        if (min == null) {
            return "最高 " + temp(max) + "°C";
        }
        if (max == null) {
            return "最低 " + temp(min) + "°C";
        }
        return temp(min) + "~" + temp(max) + "°C";
    }

    private String temp(Double value) {
        return value == null ? "--" : String.format(Locale.ROOT, "%.1f", value);
    }

    private String weatherText(Integer code) {
        if (code == null) {
            return "天气未知";
        }
        return switch (code) {
            case 0 -> "晴";
            case 1 -> "大部晴朗";
            case 2 -> "多云";
            case 3 -> "阴";
            case 45, 48 -> "雾";
            case 51, 53, 55 -> "毛毛雨";
            case 56, 57 -> "冻毛毛雨";
            case 61 -> "小雨";
            case 63 -> "中雨";
            case 65 -> "大雨";
            case 66, 67 -> "冻雨";
            case 71 -> "小雪";
            case 73 -> "中雪";
            case 75 -> "大雪";
            case 77 -> "雪粒";
            case 80, 81, 82 -> "阵雨";
            case 85, 86 -> "阵雪";
            case 95 -> "雷暴";
            case 96, 99 -> "雷暴伴冰雹";
            default -> "天气代码 " + code;
        };
    }

    private static <T> T at(List<T> list, int index) {
        return list != null && index >= 0 && index < list.size() ? list.get(index) : null;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private record CityQuery(String name, String countryCode) {
    }

    private record WeatherReport(CurrentWeather currentWeather, Daily daily) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record OpenMeteoGeocodingResponse(List<GeoResult> results) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GeoResult(String name, Double latitude, Double longitude, String country,
                     String admin1, String timezone, Long population, String feature_code) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record OpenMeteoForecastResponse(CurrentWeather current_weather, Daily daily) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CurrentWeather(Double temperature, Double windspeed, Double winddirection,
                          Integer weathercode, Integer is_day, String time) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Daily(List<String> time, List<Integer> weather_code,
                 List<Double> temperature_2m_max, List<Double> temperature_2m_min,
                 List<Double> precipitation_probability_max) {
    }
}
