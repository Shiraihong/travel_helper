package com.travelhelper.tools;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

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
 * <p>先用 Geocoding API 把城市名解析成经纬度，再查当前天气 + 未来 3 天预报。
 * 中文城市名优先用 language=zh；海外城市建议让模型传英文名（如 Tokyo）。
 */
@Component
public class WeatherTools {

    private static final Logger log = LoggerFactory.getLogger(WeatherTools.class);

    private static final String FALLBACK_MESSAGE = "天气服务暂不可用，请稍后再试。";

    private final RestClient restClient;

    public WeatherTools(@Qualifier("openMeteoRestClient") RestClient restClient) {
        this.restClient = restClient;
    }

    @Tool(description = "查询城市/景点天气（当前天气 + 未来 3 天预报），数据来自 Open-Meteo，免 Key；"
            + "支持中文城市名，海外城市建议用英文名（如 Tokyo），可带国家代码。")
    public String getWeather(
            @ToolParam(description = "城市名，如 北京、成都、Tokyo；海外城市建议用英文名") String city,
            @ToolParam(description = "可选，ISO 3166-1 两位国家代码，如 CN、JP", required = false)
            String countryCode) {
        if (city == null || city.isBlank()) {
            return "请提供城市名，例如「北京」或「Tokyo」。";
        }

        try {
            GeoResult location = geocode(city, countryCode);
            if (location == null) {
                return "未找到城市「" + city + "」。请尝试更完整的名称、英文名（如 Tokyo），"
                        + "或补充国家代码（如 JP）。";
            }
            WeatherReport report = fetchForecast(location.latitude(), location.longitude());
            return format(location, report);
        }
        catch (Exception e) {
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

    /** 先按中文名查，查不到再按英文名查；同名地点取人口最大的那个。 */
    private GeoResult geocode(String city, String countryCode) {
        List<GeoResult> results = search(city, countryCode, "zh");
        if (results.isEmpty()) {
            results = search(city, countryCode, "en");
        }
        return results.stream()
                .filter(r -> r.latitude() != null && r.longitude() != null)
                .max(Comparator
                        .comparingInt((GeoResult r) -> featureRank(r.feature_code()))
                        .thenComparingLong(r -> r.population() == null ? 0L : r.population()))
                .orElse(null);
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
        OpenMeteoGeocodingResponse response = restClient.get()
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
                        .queryParam("current",
                                "temperature_2m,apparent_temperature,relative_humidity_2m,"
                                        + "weather_code,wind_speed_10m")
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

        if (response == null || response.current() == null) {
            throw new IllegalStateException("empty forecast response");
        }
        return new WeatherReport(response.current(), response.daily());
    }

    private String format(GeoResult location, WeatherReport report) {
        StringBuilder sb = new StringBuilder();
        sb.append("地点：").append(hasText(location.name()) ? location.name() : "该地点");

        List<String> adminParts = new ArrayList<>();
        if (hasText(location.admin1())) {
            adminParts.add(location.admin1());
        }
        if (hasText(location.country()) && !location.country().equals(location.admin1())) {
            adminParts.add(location.country());
        }
        if (!adminParts.isEmpty()) {
            sb.append("（").append(String.join("，", adminParts)).append("）");
        }
        if (hasText(location.timezone())) {
            sb.append("，时区：").append(location.timezone());
        }
        sb.append("\n");

        Current current = report.current();
        sb.append("当前：").append(temp(current.temperature_2m())).append("°C，")
                .append(weatherText(current.weather_code()));
        if (current.apparent_temperature() != null) {
            sb.append("，体感 ").append(temp(current.apparent_temperature())).append("°C");
        }
        if (current.relative_humidity_2m() != null) {
            sb.append("，湿度 ").append(Math.round(current.relative_humidity_2m())).append("%");
        }
        if (current.wind_speed_10m() != null) {
            sb.append("，风速 ").append(Math.round(current.wind_speed_10m())).append(" km/h");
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

    private record WeatherReport(Current current, Daily daily) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record OpenMeteoGeocodingResponse(List<GeoResult> results) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GeoResult(String name, Double latitude, Double longitude, String country,
                     String admin1, String timezone, Long population, String feature_code) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record OpenMeteoForecastResponse(Current current, Daily daily) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Current(Double temperature_2m, Double apparent_temperature,
                   Double relative_humidity_2m, Integer weather_code, Double wind_speed_10m) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Daily(List<String> time, List<Integer> weather_code,
                 List<Double> temperature_2m_max, List<Double> temperature_2m_min,
                 List<Double> precipitation_probability_max) {
    }
}
