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

    private static final String FORECAST_URL = "https://api.example.com";
    private static final String GEOCODING_URL = "https://geocoding.example.com";

    private MockRestServiceServer forecastServer;
    private MockRestServiceServer geocodingServer;
    private WeatherTools tools;

    @BeforeEach
    void setUp() {
        RestClient.Builder forecastBuilder = RestClient.builder().baseUrl(FORECAST_URL);
        this.forecastServer = MockRestServiceServer.bindTo(forecastBuilder).build();
        RestClient.Builder geocodingBuilder = RestClient.builder().baseUrl(GEOCODING_URL);
        this.geocodingServer = MockRestServiceServer.bindTo(geocodingBuilder).build();
        this.tools = new WeatherTools(forecastBuilder.build(), geocodingBuilder.build());
    }

    @Test
    @DisplayName("城市名 + 国家代码：地理编码与预报走各自域名，返回当前/未来 3 天")
    void getWeatherReturnsCurrentAndForecast() {
        String geocoding = """
                {"results":[{"name":"东京","latitude":35.6895,"longitude":139.6917,
                  "country":"日本","admin1":"东京都","timezone":"Asia/Tokyo","population":8336599}]}
                """;
        String forecast = """
                {"current_weather":{"temperature":8.2,"windspeed":12.0,"winddirection":180,
                  "weathercode":2,"is_day":1,"time":"2026-12-07T17:00"},
                 "daily":{"time":["2026-12-07","2026-12-08","2026-12-09"],
                  "weather_code":[2,61,3],
                  "temperature_2m_max":[11.0,10.0,9.0],
                  "temperature_2m_min":[5.0,4.0,3.0],
                  "precipitation_probability_max":[20,60,10]}}
                """;
        geocodingServer.expect(requestTo(startsWith(GEOCODING_URL + "/v1/search")))
                .andRespond(withSuccess(geocoding, MediaType.APPLICATION_JSON));
        forecastServer.expect(requestTo(startsWith(FORECAST_URL + "/v1/forecast")))
                .andRespond(withSuccess(forecast, MediaType.APPLICATION_JSON));

        String result = tools.getWeather("东京, JP");

        assertThat(result)
                .contains("东京当前天气：多云，8.2°C")
                .contains("东京都")
                .contains("未来 3 天")
                .contains("12-08")
                .contains("降水概率 60%")
                .contains("Open-Meteo");
        geocodingServer.verify();
        forecastServer.verify();
    }

    @Test
    @DisplayName("已知坐标时只查一次天气")
    void getWeatherByCoordinates() {
        String forecast = """
                {"current_weather":{"temperature":20.0,"windspeed":5.0,"winddirection":90,
                  "weathercode":0,"is_day":1,"time":"2026-12-07T17:00"},
                 "daily":{"time":["2026-12-07"],"weather_code":[0],
                  "temperature_2m_max":[25.0],"temperature_2m_min":[15.0],
                  "precipitation_probability_max":[0]}}
                """;
        forecastServer.expect(requestTo(startsWith(FORECAST_URL + "/v1/forecast")))
                .andRespond(withSuccess(forecast, MediaType.APPLICATION_JSON));

        String result = tools.getWeatherByCoordinates(35.7148, 139.7967, "浅草寺");

        assertThat(result).contains("浅草寺当前天气：晴，20.0°C").contains("15.0~25.0°C");
        forecastServer.verify();
    }

    @Test
    @DisplayName("中文/英文都查不到时返回提示")
    void unknownCityReturnsHint() {
        geocodingServer.expect(requestTo(startsWith(GEOCODING_URL + "/v1/search")))
                .andRespond(withSuccess("{\"results\":[]}", MediaType.APPLICATION_JSON));
        geocodingServer.expect(requestTo(startsWith(GEOCODING_URL + "/v1/search")))
                .andRespond(withSuccess("{\"results\":[]}", MediaType.APPLICATION_JSON));

        String result = tools.getWeather("不存在的地方");

        assertThat(result).contains("未找到城市").contains("英文名");
        geocodingServer.verify();
    }

    @Test
    @DisplayName("重名地点（朝阳）返回候选，要求补充省份")
    void ambiguousCityAsksForClarification() {
        String geocoding = """
                {"results":[
                  {"name":"朝阳","latitude":37.9,"longitude":113.1,"feature_code":"PPLA3",
                   "admin1":"山西","country":"中国","population":20000},
                  {"name":"朝阳","latitude":43.8,"longitude":125.3,"feature_code":"PPLA3",
                   "admin1":"吉林","country":"中国","population":18000}
                ]}
                """;
        geocodingServer.expect(requestTo(startsWith(GEOCODING_URL + "/v1/search")))
                .andRespond(withSuccess(geocoding, MediaType.APPLICATION_JSON));

        String result = tools.getWeather("朝阳");

        assertThat(result)
                .contains("可能指多个地点")
                .contains("山西")
                .contains("吉林")
                .contains("请补充省份/城市");
        geocodingServer.verify();
    }

    @Test
    @DisplayName("HTTP 失败时返回友好兜底")
    void serverErrorReturnsFallback() {
        geocodingServer.expect(requestTo(startsWith(GEOCODING_URL + "/v1/search")))
                .andRespond(withServerError());

        String result = tools.getWeather("东京, JP");

        assertThat(result).contains("天气服务暂不可用");
        geocodingServer.verify();
    }
}
