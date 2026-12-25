package org.chobit.knot.gateway.billing;

import org.chobit.knot.gateway.kafka.msg.BillingViewMsgDto;
import org.chobit.knot.gateway.kafka.msg.BillingViewMsgDto.BillingDetailMsgDto;
import org.chobit.knot.gateway.kafka.msg.GatewayTrafficMsgDto;

import java.util.List;

/**
 * 计费聚合测试夹具：直接构造终态流量事件（可选 routing / hit / billing），不经请求上下文。
 */
final class BillingTestFixture {

    private BillingTestFixture() {
    }

    static GatewayTrafficMsgDto messageWithBilling(GatewayTrafficMsgDto.RoutingSnapshot routing,
                                                   GatewayTrafficMsgDto.HitSnapshot hit,
                                                   BillingViewMsgDto billing) {
        return message("2026-12-25T10:00:00+08:00", routing, hit, billing);
    }

    static GatewayTrafficMsgDto message(String finishedAt,
                                        GatewayTrafficMsgDto.RoutingSnapshot routing,
                                        GatewayTrafficMsgDto.HitSnapshot hit,
                                        BillingViewMsgDto billing) {
        return new GatewayTrafficMsgDto(
                "knot.gateway.traffic/1.1", "trace-1", "span-1", "req-1", "node-a",
                "2026-12-25T10:00:00+08:00", finishedAt, 10L, "CHAT_COMPLETIONS", false, null,
                routing, "success", 200, null, hit, List.of(), 0, 0, 0, false,
                null, null, billing, null, null, null, null, null, null);
    }

    static GatewayTrafficMsgDto message(String finishedAt, String ruleCode, String providerAccountCode,
                                        String modelCode, String currency, long totalTokens,
                                        String totalCost, List<BillingDetailMsgDto> details) {
        BillingViewMsgDto billing = new BillingViewMsgDto(ruleCode, "v1", "TOKEN", "PURE_TOKEN",
                totalTokens, totalCost, currency, details);
        GatewayTrafficMsgDto.RoutingSnapshot routing = ruleCode == null ? null
                : new GatewayTrafficMsgDto.RoutingSnapshot(ruleCode, "rule-name", null, null, null,
                null, null, null, null, null, null, false, "MODEL", 1);
        GatewayTrafficMsgDto.HitSnapshot hit = (providerAccountCode == null && modelCode == null) ? null
                : new GatewayTrafficMsgDto.HitSnapshot(modelCode, modelCode == null ? null : modelCode + "-up",
                providerAccountCode, "OPENAI", null, null);
        return message(finishedAt, routing, hit, billing);
    }

    static BillingDetailMsgDto detail(String type, Long quantity, String unit, String cost, String price) {
        return new BillingDetailMsgDto(type, quantity, unit, cost, price);
    }

    static BillingViewMsgDto billing(String ruleCode, String currency, long totalTokens,
                                     String totalCost, List<BillingDetailMsgDto> details) {
        return new BillingViewMsgDto(ruleCode, "v1", "TOKEN", "PURE_TOKEN",
                totalTokens, totalCost, currency, details);
    }
}
