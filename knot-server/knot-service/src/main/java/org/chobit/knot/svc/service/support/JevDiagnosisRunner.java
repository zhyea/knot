package org.chobit.knot.svc.service.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.chobit.knot.common.constants.enums.EnabledStatusEnum;
import org.chobit.knot.common.util.TextSupport;
import org.chobit.knot.dal.entity.RoutingConsumerEntity;
import org.chobit.knot.dal.entity.RoutingRuleEntity;
import org.chobit.knot.dal.mapper.RoutingConsumerMapper;
import org.chobit.knot.dal.mapper.RoutingRuleMapper;
import org.chobit.knot.svc.config.JevJudgeProperties;
import org.chobit.knot.svc.vo.routing.JevAnswerItem;
import org.chobit.knot.svc.vo.routing.RoutingDiagnosisRequestItem;
import org.chobit.knot.svc.vo.routing.RoutingDiagnosisReviewItem;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 多维验证的**语义复核**层：把「失败响应 + 请求体 + 规则归因候选」打包成 JEV 题面，
 * 经网关 {@code POST /v1/decisions} 请复核模型挑出最可能导致失败的参数。
 *
 * <p>复核补的是语义区：错误文本常常只说「invalid value」，规则只能靠协议必填与取值抓，
 * 抓不到「这个模型不接受该字段」「这两个参数互斥」这类场景性约束——与计费裁判同一分工，
 * 代码管可确定性，模型管语义。</p>
 *
 * <p>⭐ 复核只能从<b>我们给的候选字段</b>里挑（criteria 即候选），挑不到就答 {@code NONE}。
 * 这样模型不可能凭空造出请求体里不存在的字段名，界面上出现的每个字段都能在请求体里指到。</p>
 *
 * <p>降级纪律同 {@code JevBillingJudge}：未配置 / 规则或消费者缺失 / 网关拒绝 / 限流 一律
 * {@code available=false + reason}，绝不抛异常、绝不影响规则归因返回。裁判消费者 secretKey
 * 只经 {@link DecisionsTransport} 进 {@code Authorization} 头，不进请求体、不进日志。</p>
 */
@Slf4j
@Component
public class JevDiagnosisRunner {

    /** 单次 DECISIONS 调用承载的用例数：题面过大反而降低逐题准确率，超过即分批 */
    private static final int MAX_CASES_PER_CALL = 6;

    /** 错误原文送模型的长度上限 */
    private static final int MAX_ERROR_CHARS = 1200;

    /** 复核候选为「与参数无关」时的选项键 */
    private static final String OPTION_NONE = "NONE";

    private static final String DECISIONS_TRACE_NAME = "knot-routing-diagnosis";

    private static final Map<String, String> CAUSE_CRITERIA = new LinkedHashMap<>();

    static {
        CAUSE_CRITERIA.put("PARAMETER", "错误信息点名了请求体字段，或必填/取值不满足协议要求");
        CAUSE_CRITERIA.put("NON_PARAMETER", "凭据 / 权限 / 额度 / 限流 / 路由 / 网关异常，与请求体参数无关");
        CAUSE_CRITERIA.put("UNDETERMINED", "证据不足，无法判断是否由参数导致");
    }

    private final JevJudgeProperties properties;
    private final RoutingRuleMapper ruleMapper;
    private final RoutingConsumerMapper consumerMapper;
    private final DecisionsTransport transport;
    private final ObjectMapper objectMapper;

    public JevDiagnosisRunner(JevJudgeProperties properties,
                              RoutingRuleMapper ruleMapper,
                              RoutingConsumerMapper consumerMapper,
                              DecisionsTransport transport,
                              ObjectMapper objectMapper) {
        this.properties = properties;
        this.ruleMapper = ruleMapper;
        this.consumerMapper = consumerMapper;
        this.transport = transport;
        this.objectMapper = objectMapper;
    }

    /**
     * 一条待复核用例：失败输入 + 规则归因结论（候选字段由它携带）。
     */
    public record CaseInput(RoutingDiagnosisRequestItem item,
                            RoutingTestDiagnosisSupport.Finding finding) {
    }

    /**
     * 批量复核。按用例数分批调用，任一批失败只降级该批，不影响其余批次。
     *
     * @param inputs         待复核用例（调用方已剔除 2xx 用例）
     * @param gatewayBaseUrl 网关基地址（与被测同实例）
     * @return presetId → 复核结论；未送复核的用例不出现在结果里（调用方按缺失降级）
     */
    public Map<Long, RoutingDiagnosisReviewItem> review(List<CaseInput> inputs, String gatewayBaseUrl) {
        Map<Long, RoutingDiagnosisReviewItem> reviews = new LinkedHashMap<>();
        if (inputs == null || inputs.isEmpty()) {
            return reviews;
        }
        JudgeEndpoint endpoint = resolveEndpoint();
        if (endpoint.unavailableReason() != null) {
            inputs.forEach(input -> put(reviews, input, RoutingDiagnosisReviewItem.unavailable(endpoint.unavailableReason())));
            return reviews;
        }
        for (int from = 0; from < inputs.size(); from += MAX_CASES_PER_CALL) {
            List<CaseInput> chunk = inputs.subList(from, Math.min(from + MAX_CASES_PER_CALL, inputs.size()));
            reviewChunk(chunk, endpoint, gatewayBaseUrl, reviews);
        }
        return reviews;
    }

    /** 裁判端点：规则 → 消费者 → secretKey（任何一环缺失都只是「复核不可用」） */
    private JudgeEndpoint resolveEndpoint() {
        String ruleCode = TextSupport.blankToNull(properties.getJudgeRuleCode());
        if (ruleCode == null) {
            return new JudgeEndpoint(null, null, "复核未配置：knot.jev.judge-rule-code 缺失");
        }
        RoutingRuleEntity rule = ruleMapper.getByRuleCode(ruleCode);
        if (rule == null) {
            return new JudgeEndpoint(null, null, "复核规则不存在：" + ruleCode);
        }
        if (!EnabledStatusEnum.isEnabled(rule.getStatus())) {
            return new JudgeEndpoint(null, null, "复核规则未启用：" + ruleCode);
        }
        String consumerCode = TextSupport.blankToNull(rule.getConsumerCode());
        if (consumerCode == null) {
            return new JudgeEndpoint(null, null, "复核规则未绑定消费者：" + ruleCode);
        }
        RoutingConsumerEntity consumer = consumerMapper.getByCode(consumerCode);
        if (consumer == null) {
            return new JudgeEndpoint(null, null, "复核消费者不存在：" + consumerCode);
        }
        return new JudgeEndpoint(ruleCode, consumer.getSecretKey(), null);
    }

    private record JudgeEndpoint(String ruleCode, String secretKey, String unavailableReason) {
    }

    private void reviewChunk(List<CaseInput> chunk,
                             JudgeEndpoint endpoint,
                             String gatewayBaseUrl,
                             Map<Long, RoutingDiagnosisReviewItem> reviews) {
        Map<String, CaseInput> byKey = new LinkedHashMap<>();
        Map<String, Map<String, String>> fieldCriteria = new LinkedHashMap<>();
        for (int i = 0; i < chunk.size(); i++) {
            String key = "case_" + (i + 1);
            byKey.put(key, chunk.get(i));
            fieldCriteria.put(key, fieldCriteriaOf(chunk.get(i).finding()));
        }
        try {
            String raw = transport.post(gatewayBaseUrl, endpoint.secretKey(), endpoint.ruleCode(),
                    buildRequestBody(chunk, byKey.keySet(), fieldCriteria));
            mergeAnswers(raw, byKey, fieldCriteria, reviews);
        } catch (HttpStatusCodeException ex) {
            String reason = mapErrorStatus(ex.getStatusCode().value());
            chunk.forEach(input -> put(reviews, input, RoutingDiagnosisReviewItem.unavailable(reason)));
        } catch (Exception ex) {
            log.warn("路由多维验证复核失败: {}", ex.getMessage());
            chunk.forEach(input -> put(reviews, input,
                    RoutingDiagnosisReviewItem.unavailable("无法连接网关复核端点：" + ex.getMessage())));
        }
    }

    /**
     * 候选字段 → criteria：键是请求体字段路径，值是取值摘要。
     * 一条候选都没有时只留 {@code NONE}（模型不会因为没得选而编一个）。
     */
    private static Map<String, String> fieldCriteriaOf(RoutingTestDiagnosisSupport.Finding finding) {
        Map<String, String> criteria = new LinkedHashMap<>();
        for (RoutingTestDiagnosisSupport.FieldValue field : finding.fields()) {
            criteria.put(field.path(), field.value() == null ? "" : field.value());
        }
        criteria.put(OPTION_NONE, "失败与请求体参数无关，或证据不足以指向某个字段");
        return criteria;
    }

    private Map<String, Object> buildRequestBody(List<CaseInput> chunk,
                                                 java.util.Set<String> keys,
                                                 Map<String, Map<String, String>> fieldCriteria) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("subject", Map.of("purpose", DECISIONS_TRACE_NAME));
        List<Map<String, Object>> cases = new ArrayList<>();
        List<String> keyList = new ArrayList<>(keys);
        for (int i = 0; i < chunk.size(); i++) {
            CaseInput input = chunk.get(i);
            RoutingDiagnosisRequestItem item = input.item();
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("key", keyList.get(i));
            one.put("presetName", item.presetName());
            one.put("protocol", item.protocol());
            one.put("httpStatus", item.httpStatus());
            one.put("error", truncate(safe(item.responseBody()) + " " + safe(item.errorMessage())));
            one.put("requestBody", RoutingTestDiagnosisSupport.truncateBody(item.requestBody()));
            one.put("ruleCause", input.finding().cause());
            one.put("ruleSuspects", input.finding().suspects().stream()
                    .map(suspect -> suspect.path() + "（" + suspect.reason() + "）").toList());
            cases.add(one);
        }
        state.put("cases", cases);

        Map<String, Object> questions = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, String>> entry : fieldCriteria.entrySet()) {
            String key = entry.getKey();
            questions.put(key + "_field", Map.of(
                    "type", "choice",
                    "instructions", "结合 state.cases 中该用例的 error 与 requestBody，判断是哪个请求体字段导致了失败。"
                            + "只能从 criteria 的键里选一个；若失败与请求体参数无关（凭据 / 权限 / 额度 / 限流 / 路由 / 网关异常），"
                            + "或证据不足以指向具体字段，必须选 " + OPTION_NONE + "。不得选择 criteria 之外的任何值。",
                    "criteria", entry.getValue()));
            questions.put(key + "_cause", Map.of(
                    "type", "choice",
                    "instructions", "判断该用例的失败是否由请求体参数导致。必须且只能返回一个 criteria 中的 choice。",
                    "criteria", CAUSE_CRITERIA));
        }

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("state", state);
        request.put("questions", questions);
        request.put("provider", Map.of("data_collection", "deny"));
        request.put("trace", Map.of("trace_name", DECISIONS_TRACE_NAME));
        return request;
    }

    private void mergeAnswers(String raw,
                              Map<String, CaseInput> byKey,
                              Map<String, Map<String, String>> fieldCriteria,
                              Map<Long, RoutingDiagnosisReviewItem> reviews) {
        Map<String, Object> answers;
        try {
            Map<?, ?> root = objectMapper.readValue(raw, Map.class);
            Object node = root.get("answers");
            if (!(node instanceof Map<?, ?> map)) {
                throw new IllegalStateException("响应缺少 answers");
            }
            answers = new LinkedHashMap<>();
            map.forEach((key, value) -> {
                if (key instanceof String name) {
                    answers.put(name, value);
                }
            });
        } catch (Exception ex) {
            log.warn("路由多维验证复核响应解析失败: {}", ex.getMessage());
            byKey.values().forEach(input -> put(reviews, input,
                    RoutingDiagnosisReviewItem.unavailable("复核响应无法解析")));
            return;
        }
        for (Map.Entry<String, CaseInput> entry : byKey.entrySet()) {
            String key = entry.getKey();
            CaseInput input = entry.getValue();
            Map<String, String> criteria = fieldCriteria.get(key);
            JevAnswerItem fieldAnswer = parseChoice(key + "_field", answers.get(key + "_field"), criteria, "字段");
            JevAnswerItem causeAnswer = parseChoice(key + "_cause", answers.get(key + "_cause"), CAUSE_CRITERIA, "归因");
            put(reviews, input, RoutingDiagnosisReviewItem.available(
                    summaryOf(fieldAnswer, causeAnswer), List.of(fieldAnswer, causeAnswer)));
        }
    }

    @SuppressWarnings("unchecked")
    private static JevAnswerItem parseChoice(String key,
                                             Object rawAnswer,
                                             Map<String, String> criteria,
                                             String label) {
        if (!(rawAnswer instanceof Map<?, ?> map)) {
            return new JevAnswerItem(key, "choice", null, null, null, "NOT_RETURNED",
                    label + "未返回结论");
        }
        Object choice = ((Map<String, Object>) map).get("choice");
        String selected = choice == null ? null : choice.toString().trim();
        Double confidence = readDouble((Map<String, Object>) map, "confidence");
        boolean recognized = selected != null && criteria.containsKey(selected);
        String note = !recognized ? label + "未返回可识别的结论"
                : OPTION_NONE.equals(selected) ? "复核未指向具体参数" : "复核指向 " + selected;
        return new JevAnswerItem(key, "choice", recognized ? selected : null, confidence, null,
                recognized ? "ANSWERED" : "NOT_RETURNED", note);
    }

    private static String summaryOf(JevAnswerItem fieldAnswer, JevAnswerItem causeAnswer) {
        String cause = causeAnswer.getStatus().equals("ANSWERED")
                ? String.valueOf(causeAnswer.getValue()) : "未返回";
        if (!fieldAnswer.getStatus().equals("ANSWERED")) {
            return "复核归因：" + cause + "；字段：" + fieldAnswer.getNote();
        }
        String field = String.valueOf(fieldAnswer.getValue());
        String confidence = fieldAnswer.getConfidence() == null
                ? "" : "（置信度 " + String.format("%.2f", fieldAnswer.getConfidence()) + "）";
        return OPTION_NONE.equals(field)
                ? "复核归因：" + cause + "；未指向具体参数"
                : "复核归因：" + cause + "；指向 " + field + confidence;
    }

    private static void put(Map<Long, RoutingDiagnosisReviewItem> reviews,
                            CaseInput input,
                            RoutingDiagnosisReviewItem review) {
        Long presetId = input.item().presetId();
        if (presetId != null) {
            reviews.put(presetId, review);
        }
    }

    private static String mapErrorStatus(int status) {
        return switch (status) {
            case 401, 403 -> "复核凭据无权（HTTP " + status + "）";
            case 402 -> "复核余额不足（HTTP 402）";
            case 413 -> "复核请求体过大（HTTP 413）";
            case 429 -> "复核被限流（HTTP 429）";
            default -> status >= 500
                    ? "复核网关错误（HTTP " + status + "）"
                    : "复核请求失败（HTTP " + status + "）";
        };
    }

    private static Double readDouble(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text) {
            try {
                return Double.valueOf(text.trim());
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }

    private static String truncate(String text) {
        if (text == null) {
            return "";
        }
        String trimmed = text.trim();
        return trimmed.length() <= MAX_ERROR_CHARS ? trimmed : trimmed.substring(0, MAX_ERROR_CHARS) + "…";
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
