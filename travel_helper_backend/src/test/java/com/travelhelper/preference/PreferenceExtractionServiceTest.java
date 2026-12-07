package com.travelhelper.preference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;

import com.travelhelper.config.PreferenceExtractionProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 异步偏好抽取服务：用 mock ChatModel 返回固定 JSON，验证「抽取 → 合并」语义。
 * 直接测同步方法，避免异步时序带来的 flaky；@Async 的代理行为由聊天接口测试覆盖。
 */
@SpringBootTest
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:pref-extract-test;DB_CLOSE_DELAY=-1",
        "OPENCODE_API_KEY=test-key"
})
class PreferenceExtractionServiceTest {

    @Autowired
    private PreferenceExtractionService extractionService;

    @Autowired
    private UserPreferenceService preferenceService;

    @Autowired
    private UserPreferenceRepository repository;

    @Autowired
    private PreferenceExtractionProperties properties;

    @MockitoBean
    private ChatModel chatModel;

    @BeforeEach
    void setUp() {
        repository.deleteAll();
        properties.setEnabled(true);
    }

    @Test
    @DisplayName("只改预算时，不覆盖出发地和兴趣")
    void extractsBudgetChangeAndKeepsOtherFields() {
        preferenceService.merge("u1", "c1", patchInterests("北京", TravelPace.RELAXED,
                List.of("美食"), null));
        stubModel("{\"budgetLevel\":\"LUXURY\"}");

        extractionService.extractAndMerge("u1", "c2", "我预算改成奢华了");

        UserPreferenceView view = preferenceService.findView("u1").orElseThrow();
        assertThat(view.budgetLevel()).isEqualTo(BudgetLevel.LUXURY);
        assertThat(view.departureCity()).isEqualTo("北京");
        assertThat(view.pace()).isEqualTo(TravelPace.RELAXED);
        assertThat(view.interests()).contains("美食");
        assertThat(view.lastConversationId()).isEqualTo("c2");
    }

    @Test
    @DisplayName("用户说预算不设限时，清空 budget 相关字段")
    void clearsBudget() {
        preferenceService.merge("u2", null, patchBudget(null, null,
                BudgetLevel.LUXURY, "豪华"));
        stubModel("{\"clearFields\":[\"budget\"]}");

        extractionService.extractAndMerge("u2", "c2", "预算不设限了");

        UserPreferenceView view = preferenceService.findView("u2").orElseThrow();
        assertThat(view.budgetLevel()).isNull();
        assertThat(view.budgetNote()).isNull();
    }

    @Test
    @DisplayName("兴趣追加时按模型返回的完整列表合并")
    void mergesInterests() {
        preferenceService.merge("u3", null, patchInterests(null, null,
                List.of("美食"), null));
        stubModel("{\"interests\":[\"美食\",\"购物\"]}");

        extractionService.extractAndMerge("u3", "c2", "兴趣再加个购物");

        UserPreferenceView view = preferenceService.findView("u3").orElseThrow();
        assertThat(view.interests()).containsExactlyInAnyOrder("美食", "购物");
    }

    @Test
    @DisplayName("模型返回非法 JSON 时静默失败，不改库")
    void invalidJsonDoesNotBreakOrWrite() {
        preferenceService.merge("u4", null, patchInterests("上海", null, null, null));

        stubModel("这不是 JSON");

        assertThatCode(() -> extractionService.extractAndMerge("u4", "c2", "我预算改成奢华了"))
                .doesNotThrowAnyException();

        UserPreferenceView view = preferenceService.findView("u4").orElseThrow();
        assertThat(view.departureCity()).isEqualTo("上海");
        assertThat(view.budgetLevel()).isNull();
    }

    @Test
    @DisplayName("开关关闭时不调用模型")
    void disabledSkipsModelCall() {
        properties.setEnabled(false);

        extractionService.extractAndMerge("u5", "c2", "我预算改成奢华了");

        verify(chatModel, never()).call(any(Prompt.class));
    }

    @Test
    @DisplayName("旅游目的地映射到 destinationCity，而不是出发地")
    void extractsDestination() {
        stubModel("{\"destinationCity\":\"東京\"}");

        extractionService.extractAndMerge("u6", "c2", "我的旅游目的地改为东京");

        UserPreferenceView view = preferenceService.findView("u6").orElseThrow();
        assertThat(view.destinationCity()).isEqualTo("東京");
        assertThat(view.departureCity()).isNull();
    }

    private void stubModel(String json) {
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(
                        new Generation(new AssistantMessage(json)))));
    }

    private static PreferencePatch patchInterests(String city, TravelPace pace,
                                                  List<String> interests, List<String> dietary) {
        return new PreferencePatch(city, null, pace, null, null, null, null, null,
                interests, dietary, Set.of());
    }

    private static PreferencePatch patchBudget(String city, TravelPace pace,
                                               BudgetLevel budget, String note) {
        return new PreferencePatch(city, null, pace, null, null, null, budget, note,
                null, null, Set.of());
    }
}
