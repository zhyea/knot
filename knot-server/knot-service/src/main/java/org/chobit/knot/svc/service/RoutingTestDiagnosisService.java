package org.chobit.knot.svc.service;

import org.chobit.knot.common.error.BusinessException;
import org.chobit.knot.common.error.ErrorCode;
import org.chobit.knot.svc.service.support.JevDiagnosisRunner;
import org.chobit.knot.svc.service.support.RoutingTestDiagnosisSupport;
import org.chobit.knot.svc.vo.routing.RoutingDiagnosisRequest;
import org.chobit.knot.svc.vo.routing.RoutingDiagnosisRequestItem;
import org.chobit.knot.svc.vo.routing.RoutingDiagnosisResultItem;
import org.chobit.knot.svc.vo.routing.RoutingDiagnosisReviewItem;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 路由规则「多维验证」的失败归因编排：规则化归因（{@link RoutingTestDiagnosisSupport}）
 * + 语义复核（{@link JevDiagnosisRunner}）。
 *
 * <p>两段职责分明：规则段给**确定性证据**（错误文本点名字段 / 协议必填与取值不满足），
 * 复核段补**语义判断**（模型是否接受该字段、参数组合是否互斥）。复核不可用时规则段照常返回，
 * 界面只需展示降级原因——归因不是「有模型才成立」的功能。</p>
 *
 * <p>⭐ 只有失败用例需要归因，成功用例不进复核通道（省一次模型调用，也不给它编故事的机会）。</p>
 */
@Service
public class RoutingTestDiagnosisService {

    private final RoutingRuleService routingRuleService;
    private final JevDiagnosisRunner reviewRunner;

    public RoutingTestDiagnosisService(RoutingRuleService routingRuleService,
                                       JevDiagnosisRunner reviewRunner) {
        this.routingRuleService = routingRuleService;
        this.reviewRunner = reviewRunner;
    }

    /**
     * 对一批失败用例做归因。
     *
     * @param ruleId         规则主键（保持与调试端点同一资源语义：规则不存在即 404）
     * @param request        失败用例集合
     * @param gatewayBaseUrl 网关基地址（复核经网关 DECISIONS 端点，与被测同实例）
     * @return 与入参同序的归因结果
     */
    public List<RoutingDiagnosisResultItem> diagnose(Long ruleId,
                                                     RoutingDiagnosisRequest request,
                                                     String gatewayBaseUrl) {
        List<RoutingDiagnosisRequestItem> cases = request == null ? null : request.cases();
        if (cases == null || cases.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "没有可归因的失败用例");
        }
        if (cases.size() > RoutingTestDiagnosisSupport.MAX_CASES) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "单次归因最多 " + RoutingTestDiagnosisSupport.MAX_CASES + " 条用例，请分批提交");
        }
        // 归因挂在规则资源下：规则被删后不允许继续对它的用例下结论
        routingRuleService.getById(ruleId);

        // 一次算完、按序保存：结果组装不得再算第二遍（同一份输入两份结论是最难查的分叉）
        List<RoutingTestDiagnosisSupport.Finding> findings = new ArrayList<>(cases.size());
        List<JevDiagnosisRunner.CaseInput> reviewInputs = new ArrayList<>();
        for (RoutingDiagnosisRequestItem item : cases) {
            RoutingTestDiagnosisSupport.Finding finding = RoutingTestDiagnosisSupport.analyze(item);
            findings.add(finding);
            if (needsReview(item)) {
                reviewInputs.add(new JevDiagnosisRunner.CaseInput(item, finding));
            }
        }

        Map<Long, RoutingDiagnosisReviewItem> reviews = reviewRunner.review(reviewInputs, gatewayBaseUrl);

        List<RoutingDiagnosisResultItem> results = new ArrayList<>(cases.size());
        for (int i = 0; i < cases.size(); i++) {
            RoutingDiagnosisRequestItem item = cases.get(i);
            RoutingTestDiagnosisSupport.Finding finding = findings.get(i);
            RoutingDiagnosisReviewItem review = item.presetId() == null
                    ? RoutingDiagnosisReviewItem.unavailable("用例缺少预设标识，未执行复核")
                    : reviews.getOrDefault(item.presetId(),
                            RoutingDiagnosisReviewItem.unavailable("请求成功的用例不做复核"));
            results.add(new RoutingDiagnosisResultItem(
                    item.presetId(), finding.cause(), finding.summary(),
                    finding.suspects(), finding.checks(), review));
        }
        return results;
    }

    /** 2xx 无需归因：前端只送失败用例，这里只是不把成功用例塞进模型通道 */
    private static boolean needsReview(RoutingDiagnosisRequestItem item) {
        Integer status = item.httpStatus();
        return status == null || status < 200 || status >= 300;
    }
}
