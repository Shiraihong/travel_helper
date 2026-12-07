package com.travelhelper.preference;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 大模型抽取结果：字段为 null 表示「用户这句话没提到」，不要猜。
 *
 * <p>集合字段语义：
 * <ul>
 *   <li>null = 没提到；</li>
 *   <li>[] = 明确清空；</li>
 *   <li>非空 = 结合当前偏好修改后的完整列表。</li>
 * </ul>
 */
public record PreferenceExtraction(
        String departureCity,
        String destinationCity,
        TravelPace pace,
        CompanionType companionType,
        Integer adultCount,
        Integer childCount,
        BudgetLevel budgetLevel,
        String budgetNote,
        List<String> interests,
        List<String> dietary,
        List<String> clearFields
) {

    public PreferencePatch toPatch() {
        return new PreferencePatch(
                departureCity,
                destinationCity,
                pace,
                companionType,
                adultCount,
                childCount,
                budgetLevel,
                budgetNote,
                interests,
                dietary,
                clearFields == null ? Set.of() : new LinkedHashSet<>(clearFields));
    }
}
