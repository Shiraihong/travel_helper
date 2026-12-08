package com.travelhelper.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** Open-Meteo 天气工具测试：MockRestServiceServer 挡掉真实 HTTP。 */
class WeatherToolsTest {

    private static final String BASE_URL = "https://api.example.com";

    private MockRestServiceServer server;
    private WeatherTools tools;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        this.server = MockRestServiceServer.bindTo(builder).build();
        this.tools = new WeatherTools(builder.build());
    }

    @Test
    @DisplayName("城市名 + 国家代码：解析坐标并返回当前/未来 3 天")
    void getWeatherReturnsCurrentAndForecast() {
        String geocoding = """
                {"results":[{"name":"东京","latitude":35.6895,"longitude":139.6917,
                  "country":"日本","admin1":"东京都","timezone":"Asia/Tokyo","population":8336599}]}
                """;
        String forecast = """
                {"current":{"temperature_2m":8.2,"apparent_temperature":6.1,
                  "relative_humidity_2m":60,"weather_code":2,"wind_speed_10m":12.0},
                 "daily":{"time":["2026-12-07","2026-12-08","2026-12-09"],
                  "weather_code":[2,61,3],
                  "temperature_2m_max":[11.0,10.0,9.0],
                  "temperature_2m_min":[5.0,4.0,3.0],
                  "precipitation_probability_max":[20,60,10]}}
                """;
        server.expect(requestTo(startsWith(BASE_URL + "/v1/search")))
                .andRespond(withSuccess(geocoding, MediaType.APPLICATION_JSON));
        server.expect(requestTo(startsWith(BASE_URL + "/v1/forecast")))
                .andRespond(withSuccess(forecast, MediaType.APPLICATION_JSON));

        String result = tools.getWeather("东京", "JP");

        assertThat(result)
                .contains("地点：东京")
                .contains("东京都")
                .contains("当前：8.2°C")
                .contains("未来 3 天")
                .contains("12-08")
                .contains("降水概率 60%")
                .contains("Open-Meteo");
        server.verify();
    }

    @Test
    @DisplayName("已知坐标时只查一次天气")
    void getWeatherByCoordinates() {
        String forecast = """
                {"current":{"temperature_2m":20.0,"weather_code":0},
                 "daily":{"time":["2026-12-07"],"weather_code":[0],
                  "temperature_2m_max":[25.0],"temperature_2m_min":[15.0],
                  "precipitation_probability_max":[0]}}
                """;
        server.expect(requestTo(startsWith(BASE_URL + "/v1/forecast")))
                .andRespond(withSuccess(forecast, MediaType.APPLICATION_JSON));

        String result = tools.getWeatherByCoordinates(35.7148, 139.7967, "浅草寺");

        assertThat(result).contains("地点：浅草寺").contains("晴").contains("15.0~25.0°C");
        server.verify();
    }

    @Test
    @DisplayName("中文/英文都查不到时返回提示")
    void unknownCityReturnsHint() {
        server.expect(requestTo(startsWith(BASE_URL + "/v1/search")))
                .andRespond(withSuccess("{\"results\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(startsWith(BASE_URL + "/v1/search")))
                .andRespond(withSuccess("{\"results\":[]}", MediaType.APPLICATION_JSON));

        String result = tools.getWeather("不存在的地方", null);

        assertThat(result).contains("未找到城市").contains("英文名");
        server.verify();
    }

    @Test
    @DisplayName("HTTP 失败时返回友好兜底")
    void serverErrorReturnsFallback() {
        server.expect(requestTo(startsWith(BASE_URL + "/v1/search")))
                .andRespond(withServerError());

        String result = tools.getWeather("东京", "JP");

        assertThat(result).contains("天气服务暂不可用");
        server.verify();
    }
}
