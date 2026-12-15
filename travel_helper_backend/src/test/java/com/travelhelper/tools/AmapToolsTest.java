package com.travelhelper.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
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
    void searchPoiReturnsPoi() {
        String json = """
                {"status":"1","info":"OK","infocode":"10000","count":"1",
                 "pois":[{"name":"故宫博物院","address":"北京市东城区景山前街4号",
                  "location":"116.397,39.918","type":"风景名胜","cityname":"北京市","adname":"东城区"}]}
                """;
        server.expect(requestTo(startsWith(BASE_URL + "/v3/place/text")))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));

        String result = tools.searchPOI("故宫", "北京");

        assertThat(result)
                .contains("故宫博物院")
                .contains("北京市东城区景山前街4号")
                .contains("116.397,39.918")
                .contains("（景点）")
                .contains("GCJ-02")
                .contains("高德地图");
        server.verify();
    }

    @Test
    @DisplayName("泛词 + 城市：转成 types 查询，而不是 keywords")
    void genericFoodWithCityUsesTypes() {
        String json = """
                {"status":"1","info":"OK","infocode":"10000","count":"1",
                 "pois":[{"name":"全聚德烤鸭店","address":"北京市东城区前门大街30号",
                  "location":"116.397,39.899","type":"餐饮服务;中餐厅;北京菜"}]}
                """;
        server.expect(requestTo(startsWith(BASE_URL + "/v3/place/text")))
                .andExpect(requestTo(containsString("types=050000")))
                .andExpect(requestTo(containsString("citylimit=true")))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));

        String result = tools.searchPOI("好吃的", "北京");

        assertThat(result).contains("全聚德烤鸭店").contains("（餐厅）");
        server.verify();
    }

    @Test
    @DisplayName("泛词不带城市时直接提示补充城市，不发请求")
    void genericFoodWithoutCityAsksForCity() {
        String result = tools.searchPOI("好吃的", null);

        assertThat(result).contains("请补充城市");
        server.verify();
    }

    @Test
    @DisplayName("最多返回前 3 条 POI")
    void searchPoiLimitsToThreeResults() {
        String json = """
                {"status":"1","info":"OK","infocode":"10000","count":"5",
                 "pois":[
                  {"name":"POI1","address":"A1","location":"116.1,39.1","type":"餐饮服务"},
                  {"name":"POI2","address":"A2","location":"116.2,39.2","type":"餐饮服务"},
                  {"name":"POI3","address":"A3","location":"116.3,39.3","type":"餐饮服务"},
                  {"name":"POI4","address":"A4","location":"116.4,39.4","type":"餐饮服务"},
                  {"name":"POI5","address":"A5","location":"116.5,39.5","type":"餐饮服务"}
                 ]}
                """;
        server.expect(requestTo(startsWith(BASE_URL + "/v3/place/text")))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));

        String result = tools.searchPOI("餐厅", "北京");

        assertThat(result)
                .contains("POI1")
                .contains("POI3")
                .contains("（餐厅）")
                .doesNotContain("POI4")
                .doesNotContain("POI5");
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

        String result = tools.searchPOI("浅草寺", null);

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

        String result = tools.searchPOI("故宫", null);

        assertThat(result).contains("AMAP_KEY");
        server.verify();
    }

    @Test
    @DisplayName("QPS 超限时重试，第二次成功则正常返回")
    void qpsRetryThenSucceeds() {
        String qps = """
                {"status":"0","info":"QPS_HAS_EXCEEDED_THE_LIMIT","infocode":"10014"}
                """;
        String ok = """
                {"status":"1","info":"OK","infocode":"10000","count":"1",
                 "pois":[{"name":"故宫博物院","address":"北京市东城区景山前街4号",
                  "location":"116.397,39.918","type":"风景名胜"}]}
                """;
        server.expect(requestTo(startsWith(BASE_URL + "/v3/place/text")))
                .andRespond(withSuccess(qps, MediaType.APPLICATION_JSON));
        server.expect(requestTo(startsWith(BASE_URL + "/v3/place/text")))
                .andRespond(withSuccess(ok, MediaType.APPLICATION_JSON));

        String result = tools.searchPOI("故宫", "北京");

        assertThat(result).contains("故宫博物院");
        server.verify();
    }

    @Test
    @DisplayName("QPS 持续超限时返回友好提示，不抛异常")
    void qpsRetryExhaustedReturnsFriendly() {
        String qps = """
                {"status":"0","info":"QPS_HAS_EXCEEDED_THE_LIMIT","infocode":"10014"}
                """;
        server.expect(requestTo(startsWith(BASE_URL + "/v3/place/text")))
                .andRespond(withSuccess(qps, MediaType.APPLICATION_JSON));
        server.expect(requestTo(startsWith(BASE_URL + "/v3/place/text")))
                .andRespond(withSuccess(qps, MediaType.APPLICATION_JSON));
        server.expect(requestTo(startsWith(BASE_URL + "/v3/place/text")))
                .andRespond(withSuccess(qps, MediaType.APPLICATION_JSON));

        String result = tools.searchPOI("故宫", "北京");

        assertThat(result).contains("QPS").contains("请稍后再试");
        server.verify();
    }
}
