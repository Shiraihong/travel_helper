package com.travelhelper.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.travelhelper.config.AmapProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** 高德地图工具测试：MockRestServiceServer 挡掉真实 HTTP。 */
class AmapToolsTest {

    private static final String BASE_URL = "https://api.example.com";

    private MockRestServiceServer server;
    private AmapProperties properties;
    private AmapTools tools;

    @BeforeEach
    void setUp() {
        properties = new AmapProperties();
        properties.setKey("test-key");
        properties.setBaseUrl(BASE_URL);

        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        this.server = MockRestServiceServer.bindTo(builder).build();
        this.tools = new AmapTools(properties, builder.build());
    }

    @Test
    @DisplayName("国内 POI 搜索返回名称/地址/GCJ-02 坐标")
    void searchPlaceReturnsPoi() {
        String json = """
                {"status":"1","info":"OK","infocode":"10000","count":"1",
                 "pois":[{"name":"故宫博物院","address":"北京市东城区景山前街4号",
                  "location":"116.397,39.918","type":"风景名胜","cityname":"北京市","adname":"东城区"}]}
                """;
        server.expect(requestTo(startsWith(BASE_URL + "/v3/place/text")))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));

        String result = tools.searchPlace("故宫", "北京");

        assertThat(result)
                .contains("故宫博物院")
                .contains("北京市东城区景山前街4号")
                .contains("116.397,39.918")
                .contains("GCJ-02")
                .contains("高德地图");
        server.verify();
    }

    @Test
    @DisplayName("海外地点查不到时提示改用联网搜索")
    void emptyResultMentionsOverseas() {
        String json = """
                {"status":"1","info":"OK","infocode":"10000","count":"0","pois":[]}
                """;
        server.expect(requestTo(startsWith(BASE_URL + "/v3/place/text")))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));

        String result = tools.searchPlace("浅草寺", "东京");

        assertThat(result).contains("未找到").contains("高德地图仅覆盖中国大陆").contains("search");
        server.verify();
    }

    @Test
    @DisplayName("地理编码返回地址、坐标和精度")
    void geocodeAddressReturnsCoordinate() {
        String json = """
                {"status":"1","info":"OK","infocode":"10000","count":"1",
                 "geocodes":[{"formatted_address":"北京市东城区景山前街4号",
                  "province":"北京市","city":"北京市","district":"东城区",
                  "location":"116.397,39.918","level":"门牌号"}]}
                """;
        server.expect(requestTo(startsWith(BASE_URL + "/v3/geocode/geo")))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));

        String result = tools.geocodeAddress("北京市东城区景山前街4号", "北京");

        assertThat(result)
                .contains("北京市东城区景山前街4号")
                .contains("116.397,39.918")
                .contains("门牌号");
        server.verify();
    }

    @Test
    @DisplayName("未配置 AMAP_KEY 时直接返回提示，不发请求")
    void missingKeyReturnsHint() {
        properties.setKey("");

        String result = tools.searchPlace("故宫", "北京");

        assertThat(result).contains("AMAP_KEY");
        server.verify();
    }
}
