package org.chobit.knot.svc.service.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.chobit.knot.common.constants.enums.EnabledStatusEnum;
import org.chobit.knot.dal.entity.RoutingConsumerEntity;
import org.chobit.knot.dal.entity.RoutingRuleEntity;
import org.chobit.knot.dal.mapper.RoutingConsumerMapper;
import org.chobit.knot.dal.mapper.RoutingRuleMapper;
import org.chobit.knot.svc.config.JevJudgeProperties;
import org.chobit.knot.svc.vo.routing.RoutingDiagnosisRequestItem;
import org.chobit.knot.svc.vo.routing.RoutingDiagnosisReviewItem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link JevDiagnosisRunner} 单测：钉住「复核只是增强，不能成为单点」这条底线。
 *
 * <p>没配裁判规则、规则被删、凭据无权、限流——四种情况都必须降级成 {@code available=false}，
 * 而不是抛异常把整批归因打掉。另一条是题面口径：复核只能在<b>我们给的候选字段</b>里挑，
 * criteria 里必须同时有候选路径与 {@code NONE}，否则模型会开始编字段名。</p>
 */
class JevDiagnosisRunnerTest {

    private static final String GATEWAY = "http://127.0.0.1:9090";

    private final RoutingRuleMapper ruleMapper = mock(RoutingRuleMapper.class);
    private final RoutingConsumerMapper consumerMapper = mock(RoutingConsumerMapper.class);
    private final JevJudgeProperties properties = new JevJudgeProperties();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("未配置裁判规则 → 全部降级为不可用，且不发起任何调用")
    void unconfigured() {
        properties.setJudgeRuleCode(null);
        CapturingTransport transport = new CapturingTransport("{}");
        JevDiagnosisRunner runner = runner(transport);

        Map<Long, RoutingDiagnosisReviewItem> reviews = runner.review(List.of(input(1L)), GATEWAY);

        assertEquals(1, reviews.size());
        assertFalse(reviews.get(1L).available());
        assertTrue(reviews.get(1L).reason().contains("未配置"));
        assertEquals(0, transport.calls);
    }

    @Test
    @DisplayName("规则未启用 → 降级为不可用（不把禁用的裁判当可用）")
    void ruleDisabled() {
        givenRule(EnabledStatusEnum.DISABLED.code());
        CapturingTransport transport = new CapturingTransport("{}");
        JevDiagnosisRunner runner = runner(transport);

        Map<Long, RoutingDiagnosisReviewItem> reviews = runner.review(List.of(input(1L)), GATEWAY);

        assertFalse(reviews.get(1L).available());
        assertTrue(reviews.get(1L).reason().contains("未启用"));
        assertEquals(0, transport.calls);
    }

    @Test
    @DisplayName("正常复核：criteria 含候选字段与 NONE，答案按用例回填")
    void reviewSucceeds() {
        givenRule(EnabledStatusEnum.ENABLED.code());
        CapturingTransport transport = new CapturingTransport("""
                {"answers":{
                  "case_1_field":{"choice":"temperature","confidence":0.82},
                  "case_1_cause":{"choice":"PARAMETER","confidence":0.9}
                }}
                """);
        JevDiagnosisRunner runner = runner(transport);

        Map<Long, RoutingDiagnosisReviewItem> reviews = runner.review(List.of(input(7L)), GATEWAY);

        RoutingDiagnosisReviewItem review = reviews.get(7L);
        assertTrue(review.available());
        assertEquals(2, review.answers().size());
        assertTrue(review.summary().contains("temperature"));
        // 题面口径：候选字段 + NONE 必须同时在 criteria 里
        Map<String, Object> questions = asMap(transport.lastBody.get("questions"));
        Map<String, Object> fieldQuestion = asMap(questions.get("case_1_field"));
        Map<String, Object> criteria = asMap(fieldQuestion.get("criteria"));
        assertTrue(criteria.containsKey("temperature"), "criteria 应含候选字段：" + criteria.keySet());
        assertTrue(criteria.containsKey("NONE"), "criteria 必须含 NONE 出口：" + criteria.keySet());
        assertEquals("choice", fieldQuestion.get("type"));
    }

    @Test
    @DisplayName("复核端点限流 → 降级为不可用并说明原因")
    void rateLimited() {
        givenRule(EnabledStatusEnum.ENABLED.code());
        CapturingTransport transport = new CapturingTransport("{}");
        transport.failure = new HttpClientErrorException(HttpStatus.TOO_MANY_REQUESTS);
        JevDiagnosisRunner runner = runner(transport);

        Map<Long, RoutingDiagnosisReviewItem> reviews = runner.review(List.of(input(3L)), GATEWAY);

        assertFalse(reviews.get(3L).available());
        assertTrue(reviews.get(3L).reason().contains("限流"));
    }

    @Test
    @DisplayName("响应缺 answers → 降级为不可用（不把空响应当「无问题」）")
    void malformedResponse() {
        givenRule(EnabledStatusEnum.ENABLED.code());
        JevDiagnosisRunner runner = runner(new CapturingTransport("{\"id\":\"x\"}"));

        Map<Long, RoutingDiagnosisReviewItem> reviews = runner.review(List.of(input(4L)), GATEWAY);

        assertFalse(reviews.get(4L).available());
        assertTrue(reviews.get(4L).reason().contains("解析"));
    }

    @Test
    @DisplayName("超过 6 条用例分批调用（题面过大反而降低逐题准确率）")
    void batchesLargeInput() {
        givenRule(EnabledStatusEnum.ENABLED.code());
        CapturingTransport transport = new CapturingTransport("""
                {"answers":{}}
                """);
        JevDiagnosisRunner runner = runner(transport);
        List<JevDiagnosisRunner.CaseInput> inputs = new ArrayList<>();
        for (long i = 1; i <= 7; i++) {
            inputs.add(input(i));
        }

        runner.review(inputs, GATEWAY);

        assertEquals(2, transport.calls);
    }

    @Test
    @DisplayName("未配置时不触达消费者查询（缺配置不该产生无意义的 DB 读）")
    void unconfiguredSkipsLookup() {
        properties.setJudgeRuleCode(" ");
        JevDiagnosisRunner runner = runner(new CapturingTransport("{}"));

        runner.review(List.of(input(1L)), GATEWAY);

        verify(ruleMapper, never()).getByRuleCode(anyString());
        verify(consumerMapper, never()).getByCode(anyString());
    }

    // ===================== 工具 =====================

    private JevDiagnosisRunner runner(DecisionsTransport transport) {
        return new JevDiagnosisRunner(properties, ruleMapper, consumerMapper, transport, objectMapper);
    }

    private void givenRule(int status) {
        properties.setJudgeRuleCode("jev-judge");
        RoutingRuleEntity rule = new RoutingRuleEntity();
        rule.setRuleCode("jev-judge");
        rule.setStatus(status);
        rule.setConsumerCode("jev-consumer");
        when(ruleMapper.getByRuleCode("jev-judge")).thenReturn(rule);
        RoutingConsumerEntity consumer = new RoutingConsumerEntity();
        consumer.setConsumerCode("jev-consumer");
        consumer.setSecretKey("sk-test");
        when(consumerMapper.getByCode("jev-consumer")).thenReturn(consumer);
    }

    private static JevDiagnosisRunner.CaseInput input(Long presetId) {
        RoutingDiagnosisRequestItem item = new RoutingDiagnosisRequestItem(
                presetId, "用例" + presetId, "CHAT_COMPLETIONS", 400,
                Map.of("messages", List.of(Map.of("role", "user", "content", "hi")), "temperature", 3),
                "{\"error\":{\"message\":\"temperature must be <= 2\"}}", "");
        return new JevDiagnosisRunner.CaseInput(item, RoutingTestDiagnosisSupport.analyze(item));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    /** 捕获请求体、可注入失败的假通道（不碰真实网关） */
    private static final class CapturingTransport implements DecisionsTransport {

        private final String response;
        private Map<String, Object> lastBody = new LinkedHashMap<>();
        private RuntimeException failure;
        private int calls;

        private CapturingTransport(String response) {
            this.response = response;
        }

        @Override
        public String post(String gatewayBaseUrl, String bearerToken, String ruleCode, Map<String, Object> body) {
            calls += 1;
            lastBody = body;
            if (failure != null) {
                throw failure;
            }
            return response;
        }
    }
}
