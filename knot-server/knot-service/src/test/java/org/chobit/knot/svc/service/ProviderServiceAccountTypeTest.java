package org.chobit.knot.svc.service;

import com.github.pagehelper.Page;
import com.github.pagehelper.PageHelper;
import org.chobit.knot.adapter.auth.BearerAuthApplier;
import org.chobit.knot.adapter.auth.UpstreamAuthApplierCatalog;
import org.chobit.knot.common.error.BusinessException;
import org.chobit.knot.common.error.ErrorCode;
import org.chobit.knot.common.model.PageRequest;
import org.chobit.knot.common.model.PageResult;
import org.chobit.knot.common.model.QuotaPolicy;
import org.chobit.knot.common.model.RateLimitPolicy;
import org.chobit.knot.dal.entity.ProviderAccountEntity;
import org.chobit.knot.dal.entity.ProviderCredentialEntity;
import org.chobit.knot.dal.entity.ProviderProfileEntity;
import org.chobit.knot.dal.mapper.ProviderAccountMapper;
import org.chobit.knot.dal.mapper.ProviderCredentialMapper;
import org.chobit.knot.dal.mapper.ProviderProfileMapper;
import org.chobit.knot.svc.auth.CurrentAuth;
import org.chobit.knot.svc.converter.ProviderConverter;
import org.chobit.knot.svc.converter.SharedMappings;
import org.chobit.knot.svc.dto.provider.ProviderAccountDto;
import org.chobit.knot.svc.model.TrafficPolicies;
import org.chobit.knot.svc.service.support.ProviderCredentialSupport;
import org.chobit.knot.svc.service.support.ResourceTrafficPolicySupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 供应商账户类型（accountType）：创建/更新校验与归一化、列表筛选透传。
 */
class ProviderServiceAccountTypeTest {

    private final ProviderAccountMapper accountMapper = mock(ProviderAccountMapper.class);
    private final ProviderProfileMapper profileMapper = mock(ProviderProfileMapper.class);
    private final ProviderCredentialMapper credentialMapper = mock(ProviderCredentialMapper.class);
    private final ProviderConverter converter = newConverter();
    private final StubCredentialSupport credentialSupport = new StubCredentialSupport();
    private final StubTrafficPolicySupport trafficSupport = new StubTrafficPolicySupport();

    private ProviderService service() {
        return new ProviderService(accountMapper, profileMapper, credentialMapper, converter,
                credentialSupport, new CurrentAuth(), trafficSupport,
                new UpstreamAuthApplierCatalog(List.of(new BearerAuthApplier())));
    }

    @AfterEach
    void clearPage() {
        PageHelper.clearPage();
    }

    @Test
    void createRejectsMissingAccountType() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service().create(request(null)));
        assertEquals(ErrorCode.VALIDATION_ERROR.code(), ex.getCode());
        assertTrue(ex.getMessage().contains("账户类型"));
    }

    @Test
    void createRejectsUnknownAccountType() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service().create(request("HOUSE")));
        assertEquals(ErrorCode.VALIDATION_ERROR.code(), ex.getCode());
    }

    @Test
    void updateRejectsMissingAccountType() {
        ProviderAccountEntity existing = new ProviderAccountEntity();
        existing.setId(9L);
        existing.setCode("acc-1");
        existing.setProviderCode("openai");
        when(accountMapper.getById(9L)).thenReturn(existing);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service().update(9L, request(null)));
        assertEquals(ErrorCode.VALIDATION_ERROR.code(), ex.getCode());
        assertTrue(ex.getMessage().contains("账户类型"));
    }

    @Test
    void updateRejectsProviderChangeWhenAccountBoundToModel() {
        ProviderAccountEntity existing = new ProviderAccountEntity();
        existing.setId(9L);
        existing.setCode("acc-1");
        existing.setProviderCode("openai");
        when(accountMapper.getById(9L)).thenReturn(existing);
        when(profileMapper.getByCode("azure")).thenReturn(new ProviderProfileEntity());
        when(accountMapper.countModelsByAccountCode("acc-1")).thenReturn(1L);
        ProviderAccountDto request = new ProviderAccountDto(null, "azure", null, "acc-1", "OFFICIAL",
                "https://api.openai.com", true, null, null,
                "api-key", null, Map.of("apiKey", "sk-test"), null, List.of(), 0L);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service().update(9L, request));

        assertEquals(ErrorCode.CONFLICT.code(), ex.getCode());
        assertTrue(ex.getMessage().contains("不可修改所属供应商"));
        verify(accountMapper, org.mockito.Mockito.never()).update(any(ProviderAccountEntity.class));
    }

    @Test
    void createNormalizesAccountTypeBeforePersisting() {
        when(profileMapper.getByCode("openai")).thenReturn(new ProviderProfileEntity());
        when(accountMapper.countByCode("acc-1", null)).thenReturn(0L);
        AtomicReference<ProviderAccountEntity> saved = new AtomicReference<>();
        when(accountMapper.insert(any(ProviderAccountEntity.class))).thenAnswer(inv -> {
            ProviderAccountEntity entity = inv.getArgument(0);
            entity.setId(1L);
            saved.set(entity);
            return 1;
        });
        when(accountMapper.getById(1L)).thenAnswer(inv -> saved.get());
        when(accountMapper.countModelsByAccountCode("acc-1")).thenReturn(0L);

        ProviderAccountDto result = service().create(request(" official_transfer "));

        assertEquals("OFFICIAL_TRANSFER", saved.get().getAccountType());
        assertEquals("OFFICIAL_TRANSFER", result.accountType());
        verify(accountMapper).insert(any(ProviderAccountEntity.class));
    }

    @Test
    void listPassesAccountTypeFilterToMapper() {
        Page<ProviderAccountEntity> page = new Page<>(1, 10);
        page.setTotal(1);
        ProviderAccountEntity entity = new ProviderAccountEntity();
        entity.setId(2L);
        entity.setProviderCode("openai");
        entity.setCode("acc-pool");
        entity.setAccountType("POOL");
        page.add(entity);
        when(accountMapper.list("pool", null, "POOL")).thenReturn(page);

        PageResult<ProviderAccountDto> result = service().list(new PageRequest(1, 10), "pool", null, "POOL");

        assertEquals(1, result.list().size());
        assertEquals("POOL", result.list().get(0).accountType());
        verify(accountMapper).list("pool", null, "POOL");
    }

    private ProviderAccountDto request(String accountType) {
        return new ProviderAccountDto(null, "openai", null, "acc-1", accountType,
                "https://api.openai.com", true, null, null,
                "api-key", null, Map.of("apiKey", "sk-test"), null, List.of(), 0L);
    }

    private static ProviderConverter newConverter() {
        ProviderConverter mapper = Mappers.getMapper(ProviderConverter.class);
        try {
            Field field = mapper.getClass().getDeclaredField("sharedMappings");
            field.setAccessible(true);
            field.set(mapper, new SharedMappings());
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("无法初始化 ProviderConverter 的 sharedMappings", ex);
        }
        return mapper;
    }

    private static final class StubCredentialSupport extends ProviderCredentialSupport {
        StubCredentialSupport() {
            super(null, null, null);
        }

        @Override
        public void saveAuthConfig(Long providerId, String credentialType, String authApplier,
                                   Map<String, Object> authConfig) {
            // 账户类型用例不关注凭据落库
        }

        @Override
        public Map<String, Object> toAuthConfig(ProviderCredentialEntity credential) {
            return defaultAuthConfig();
        }

        @Override
        public String credentialType(ProviderCredentialEntity credential) {
            return "api-key";
        }

        @Override
        public String authApplier(ProviderCredentialEntity credential) {
            return null;
        }
    }

    private static final class StubTrafficPolicySupport extends ResourceTrafficPolicySupport {
        StubTrafficPolicySupport() {
            super(null, null, null, null);
        }

        @Override
        public TrafficPolicies load(String resourceType, Long resourceId) {
            return null;
        }

        @Override
        public long countBindings(String resourceType, String resourceCode) {
            return 0L;
        }

        @Override
        public void save(String resourceType, Long resourceId, RateLimitPolicy rateLimit, List<QuotaPolicy> quotas) {
            // 账户类型用例不关注频控落库
        }
    }
}
