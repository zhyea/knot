package org.chobit.knot.svc.service;

import org.chobit.knot.common.constants.enums.EnabledStatusEnum;
import org.chobit.knot.common.error.BusinessException;
import org.chobit.knot.common.error.ErrorCode;
import org.chobit.knot.common.model.QuotaPolicy;
import org.chobit.knot.common.model.RateLimitPolicy;
import org.chobit.knot.dal.entity.BillingRuleEntity;
import org.chobit.knot.dal.entity.LogicalModelEntity;
import org.chobit.knot.dal.entity.ModelAccountEntity;
import org.chobit.knot.dal.entity.ModelEntity;
import org.chobit.knot.dal.entity.ProviderAccountEntity;
import org.chobit.knot.dal.mapper.AsyncTaskProfileMapper;
import org.chobit.knot.dal.mapper.BillingRuleMapper;
import org.chobit.knot.dal.mapper.DiscountPolicyMapper;
import org.chobit.knot.dal.mapper.LogicalModelMapper;
import org.chobit.knot.dal.mapper.ModelAccountMapper;
import org.chobit.knot.dal.mapper.ModelApiBindingMapper;
import org.chobit.knot.dal.mapper.ModelMapper;
import org.chobit.knot.dal.mapper.ProviderAccountMapper;
import org.chobit.knot.svc.converter.ModelConverter;
import org.chobit.knot.svc.dto.model.ModelAccountBindingDto;
import org.chobit.knot.svc.dto.model.ModelDto;
import org.chobit.knot.svc.model.TrafficPolicies;
import org.chobit.knot.svc.service.support.ModelApiBindingSupport;
import org.chobit.knot.svc.service.support.ResourceTrafficPolicySupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 号池管理端写路径：账户绑定校验、落库归一、详情补全与改码同步。
 */
class ModelServiceAccountBindingTest {

    private static final Long MODEL_ID = 100L;
    private static final String MODEL_CODE = "gpt-4o";

    private final ModelMapper modelMapper = mock(ModelMapper.class);
    private final ModelAccountMapper modelAccountMapper = mock(ModelAccountMapper.class);
    private final DiscountPolicyMapper discountPolicyMapper = mock(DiscountPolicyMapper.class);
    private final ModelApiBindingMapper bindingMapper = mock(ModelApiBindingMapper.class);
    private final AsyncTaskProfileMapper asyncTaskProfileMapper = mock(AsyncTaskProfileMapper.class);
    private final LogicalModelMapper logicalModelMapper = mock(LogicalModelMapper.class);
    private final BillingRuleMapper billingRuleMapper = mock(BillingRuleMapper.class);
    private final ProviderAccountMapper providerAccountMapper = mock(ProviderAccountMapper.class);
    private final ModelConverter modelConverter = mock(ModelConverter.class);

    private static final ResourceTrafficPolicySupport trafficPolicySupport = new ResourceTrafficPolicySupport(null, null, null, null) {
        @Override
        public void save(String resourceType, Long resourceId, RateLimitPolicy rateLimit, List<QuotaPolicy> quotas) {
        }

        @Override
        public TrafficPolicies load(String resourceType, Long resourceId) {
            return null;
        }

        @Override
        public long countBindings(String resourceType, String resourceCode) {
            return 0L;
        }
    };

    private final ModelService service = new ModelService(
            modelMapper, modelAccountMapper, discountPolicyMapper, new ModelApiBindingSupport(bindingMapper, asyncTaskProfileMapper),
            logicalModelMapper, billingRuleMapper, providerAccountMapper,
            modelConverter, trafficPolicySupport, null, null);

    @BeforeEach
    void setUp() {
        ModelEntity entity = new ModelEntity();
        entity.setId(MODEL_ID);
        entity.setModelCode(MODEL_CODE);
        entity.setUpstreamModel(MODEL_CODE);
        entity.setProviderAccountCode("acct-1");
        entity.setStatus(EnabledStatusEnum.ENABLED.code());
        when(modelMapper.getById(MODEL_ID)).thenReturn(entity);
        when(modelMapper.countByModelCode(any(), eq(MODEL_ID))).thenReturn(0L);

        LogicalModelEntity logicalModel = new LogicalModelEntity();
        logicalModel.setModelCode("logical-gpt");
        logicalModel.setModelType("CHAT");
        logicalModel.setStatus(EnabledStatusEnum.ENABLED.code());
        when(logicalModelMapper.getByCode("logical-gpt")).thenReturn(logicalModel);

        BillingRuleEntity rule = new BillingRuleEntity();
        rule.setCode("billing-1");
        when(billingRuleMapper.getByCode("billing-1")).thenReturn(rule);

        when(modelConverter.toEntity(any(ModelDto.class))).thenAnswer(invocation -> new ModelEntity());
        when(modelConverter.toDto(any(ModelEntity.class))).thenAnswer(invocation -> {
            ModelEntity source = invocation.getArgument(0);
            return new ModelDto(source.getId(), source.getModelCode(), source.getUpstreamModel(),
                    source.getProviderAccountCode(), null, null, null, "1.0.0", source.getBasePath(),
                    null, true, "logical-gpt", "billing-1", null, null, List.of(), false, null,
                    null, null, null, null, null);
        });
        when(bindingMapper.listByModelId(MODEL_ID)).thenReturn(List.of());
    }

    @Test
    void savesNormalizedBindingsWithDefaults() {
        account("acct-1", "prov-1");
        account("acct-2", "prov-1");

        service.update(MODEL_ID, request(List.of(
                new ModelAccountBindingDto(" acct-1 ", null, null, 30, 5, false),
                new ModelAccountBindingDto("acct-2", null, null, null, null, null))));

        ArgumentCaptor<ModelAccountEntity> captor = ArgumentCaptor.forClass(ModelAccountEntity.class);
        verify(modelAccountMapper, times(2)).insert(captor.capture());
        verify(modelAccountMapper).deleteByModelCode(MODEL_CODE);
        List<ModelAccountEntity> saved = captor.getAllValues();
        assertEquals("acct-1", saved.get(0).getProviderAccountCode());
        assertEquals(30, saved.get(0).getWeight());
        assertEquals(5, saved.get(0).getPriority());
        assertEquals(EnabledStatusEnum.DISABLED.code(), saved.get(0).getStatus());
        assertEquals("acct-2", saved.get(1).getProviderAccountCode());
        assertEquals(100, saved.get(1).getWeight());
        assertEquals(100, saved.get(1).getPriority());
        assertEquals(EnabledStatusEnum.ENABLED.code(), saved.get(1).getStatus());
    }

    @Test
    void rejectsEmptyAccounts() {
        assertValidation("请至少绑定一个供应商账户", request(List.of()));
    }

    @Test
    void rejectsDuplicateAccountCodes() {
        account("acct-1", "prov-1");
        assertValidation("账户绑定重复：acct-1", request(List.of(
                new ModelAccountBindingDto("acct-1", null, null, 100, 100, true),
                new ModelAccountBindingDto("acct-1", null, null, 50, 50, true))));
    }

    @Test
    void rejectsAccountsFromDifferentProviders() {
        account("acct-1", "prov-1");
        account("acct-2", "prov-2");
        assertValidation("同一模型只能绑定同一供应商的账户", request(List.of(
                new ModelAccountBindingDto("acct-1", null, null, 100, 100, true),
                new ModelAccountBindingDto("acct-2", null, null, 100, 100, true))));
    }

    @Test
    void rejectsNegativeWeight() {
        account("acct-1", "prov-1");
        assertValidation("权重不能为负数", request(List.of(
                new ModelAccountBindingDto("acct-1", null, null, -1, 100, true))));
    }

    @Test
    void rejectsEnabledModelWithoutEnabledBinding() {
        account("acct-1", "prov-1");
        assertValidation("启用模型至少需要一个启用的账户绑定", request(List.of(
                new ModelAccountBindingDto("acct-1", null, null, 100, 100, false))));
    }

    @Test
    void rejectsLeastLoadStrategy() {
        account("acct-1", "prov-1");
        ModelDto request = new ModelDto(MODEL_ID, MODEL_CODE, MODEL_CODE, "acct-1", null, null, "CHAT",
                "1.0.0", "/ep-1", null, true, "logical-gpt", "billing-1", null, null, List.of(),
                false, null, null, null,
                List.of(new ModelAccountBindingDto("acct-1", null, null, 100, 100, true)),
                "LEAST_LOAD", 1);
        assertValidation("不支持的账户选择策略：LEAST_LOAD", request);
    }

    @Test
    void renameSyncsAccountBindingModelCode() {
        ModelDto request = new ModelDto(MODEL_ID, "gpt-4o-new", MODEL_CODE, "acct-1", null, null, "CHAT",
                "1.0.0", "/ep-1", null, true, "logical-gpt", "billing-1", null, null, List.of(),
                false, null, null, null,
                List.of(new ModelAccountBindingDto("acct-1", null, null, 100, 100, true)),
                "WEIGHTED", 1);
        account("acct-1", "prov-1");

        service.update(MODEL_ID, request);

        verify(modelAccountMapper).updateModelCode(MODEL_CODE, "gpt-4o-new");
        verify(modelAccountMapper).deleteByModelCode("gpt-4o-new");
    }

    @Test
    void detailIncludesEnrichedAccountsAndCount() {
        ModelAccountEntity first = bindingRow(1L, "acct-1", 70, 10, 1);
        ModelAccountEntity second = bindingRow(2L, "acct-2", 30, 20, 0);
        when(modelAccountMapper.listByModelCode(MODEL_CODE)).thenReturn(List.of(first, second));
        ProviderAccountEntity a1 = account("acct-1", "prov-1");
        a1.setAccountType("OFFICIAL");
        a1.setProviderName("OpenAI");
        ProviderAccountEntity a2 = account("acct-2", "prov-1");
        a2.setAccountType("POOL");
        a2.setProviderName("OpenAI");

        ModelDto detail = service.getById(MODEL_ID);

        assertEquals(2, detail.accounts().size());
        assertEquals(2, detail.accountCount());
        assertEquals("acct-1", detail.accounts().get(0).accountCode());
        assertEquals("OFFICIAL", detail.accounts().get(0).accountType());
        assertEquals("OpenAI", detail.accounts().get(0).providerName());
        assertEquals(70, detail.accounts().get(0).weight());
        assertEquals(10, detail.accounts().get(0).priority());
        assertTrue(detail.accounts().get(0).enabled());
        assertEquals("acct-2", detail.accounts().get(1).accountCode());
        assertTrue(!detail.accounts().get(1).enabled());
    }

    // ---------- 夹具 ----------

    private void assertValidation(String expectedMessage, ModelDto request) {
        BusinessException ex = assertThrows(BusinessException.class, () -> service.update(MODEL_ID, request));
        assertEquals(ErrorCode.VALIDATION_ERROR.code(), ex.getCode());
        assertTrue(ex.getMessage().contains(expectedMessage), ex.getMessage());
        verify(modelMapper, never()).update(any());
    }

    private ProviderAccountEntity account(String code, String providerCode) {
        ProviderAccountEntity entity = new ProviderAccountEntity();
        entity.setCode(code);
        entity.setProviderCode(providerCode);
        entity.setStatus(EnabledStatusEnum.ENABLED.code());
        when(providerAccountMapper.getByCode(code)).thenReturn(entity);
        return entity;
    }

    private static ModelAccountEntity bindingRow(Long id, String accountCode, int weight, int priority, int status) {
        ModelAccountEntity entity = new ModelAccountEntity();
        entity.setId(id);
        entity.setModelCode(MODEL_CODE);
        entity.setProviderAccountCode(accountCode);
        entity.setWeight(weight);
        entity.setPriority(priority);
        entity.setStatus(status);
        return entity;
    }

    private static ModelDto request(List<ModelAccountBindingDto> accounts) {
        return new ModelDto(MODEL_ID, MODEL_CODE, MODEL_CODE, "acct-1", null, null, "CHAT",
                "1.0.0", "/ep-1", null, true, "logical-gpt", "billing-1", null, null, List.of(),
                false, null, null, null, accounts, "WEIGHTED", accounts.size());
    }
}
