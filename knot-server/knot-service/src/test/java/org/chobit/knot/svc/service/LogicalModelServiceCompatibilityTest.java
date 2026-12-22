package org.chobit.knot.svc.service;

import org.chobit.knot.common.error.BusinessException;
import org.chobit.knot.common.error.ErrorCode;
import org.chobit.knot.dal.entity.LogicalModelEntity;
import org.chobit.knot.dal.mapper.ExternalModelMapper;
import org.chobit.knot.dal.mapper.LogicalModelMapper;
import org.chobit.knot.dal.mapper.ModelMapper;
import org.chobit.knot.svc.converter.LogicalModelConverter;
import org.chobit.knot.svc.dto.model.LogicalModelDto;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LogicalModelServiceCompatibilityTest {

    private static final Long ID = 10L;
    private static final String CODE = "gpt-5.2";

    private final LogicalModelMapper logicalModelMapper = mock(LogicalModelMapper.class);
    private final ModelMapper modelMapper = mock(ModelMapper.class);
    private final ExternalModelMapper externalModelMapper = mock(ExternalModelMapper.class);
    private final LogicalModelService service = new LogicalModelService(
            logicalModelMapper, modelMapper, externalModelMapper, new LogicalModelConverter());

    private static LogicalModelDto request(List<String> compatible) {
        return new LogicalModelDto(ID, CODE, "GPT 5.2", "CHAT", "gpt", null,
                List.of(), List.of(), null, null, List.of(), List.of(), null, "PUBLIC", 2, true, false,
                0, false, null, null, null, List.of(), 0L, compatible);
    }

    private static LogicalModelEntity entity(String code, String type, int status) {
        LogicalModelEntity entity = new LogicalModelEntity();
        entity.setId(ID);
        entity.setModelCode(code);
        entity.setModelName("name-" + code);
        entity.setModelType(type);
        entity.setStatus(status);
        entity.setIsDeleted(0);
        return entity;
    }

    private static void assertCode(ErrorCode expected, org.junit.jupiter.api.function.Executable executable) {
        BusinessException error = assertThrows(BusinessException.class, executable);
        assertEquals(expected.code(), error.getCode());
    }

    @Test
    void createSavesNormalizedCompatibleCodesAndDetailReturnsThem() {
        when(logicalModelMapper.countByModelCode(CODE, null)).thenReturn(0L);
        when(logicalModelMapper.insert(any())).thenAnswer(invocation -> {
            LogicalModelEntity inserted = invocation.getArgument(0);
            inserted.setId(ID);
            return 1;
        });
        when(logicalModelMapper.getById(ID)).thenReturn(entity(CODE, "CHAT", 1));
        when(logicalModelMapper.listCompatibleModelCodes(CODE)).thenReturn(List.of("gpt-6-luna"));
        when(logicalModelMapper.listMappings(CODE)).thenReturn(List.of());
        when(logicalModelMapper.countBindingsByModelCode(CODE)).thenReturn(1L);
        when(logicalModelMapper.getByCode(CODE)).thenReturn(entity(CODE, "CHAT", 1));
        when(logicalModelMapper.getByCode("gpt-6-luna")).thenReturn(entity("gpt-6-luna", "CHAT", 1));

        LogicalModelDto result = service.create(request(List.of(" gpt-6-luna ", "", "gpt-6-luna")));

        assertEquals(List.of("gpt-6-luna"), result.compatibleLogicalModelCodes());
        verify(logicalModelMapper).deleteCompatibilitiesByLogicalModelCode(CODE);
        verify(logicalModelMapper).insertCompatibility(CODE, "gpt-6-luna");
    }

    @Test
    void updateWithNullCompatibleCodesKeepsExistingRelations() {
        when(logicalModelMapper.getById(ID)).thenReturn(entity(CODE, "CHAT", 1));
        when(logicalModelMapper.getByCode(CODE)).thenReturn(entity(CODE, "CHAT", 1));
        when(logicalModelMapper.listCompatibleModelCodes(CODE)).thenReturn(List.of());
        when(logicalModelMapper.listMappings(CODE)).thenReturn(List.of());

        service.update(ID, request(null));

        verify(logicalModelMapper).update(any());
        verify(logicalModelMapper, never()).deleteCompatibilitiesByLogicalModelCode(anyString());
        verify(logicalModelMapper, never()).insertCompatibility(anyString(), anyString());
    }

    @Test
    void rejectsSelfCompatibility() {
        when(logicalModelMapper.getById(ID)).thenReturn(entity(CODE, "CHAT", 1));

        assertCode(ErrorCode.VALIDATION_ERROR, () -> service.update(ID, request(List.of(CODE))));
        verify(logicalModelMapper, never()).update(any());
    }

    @Test
    void rejectsMissingOrDisabledOrMismatchedOrReciprocalTarget() {
        when(logicalModelMapper.getById(ID)).thenReturn(entity(CODE, "CHAT", 1));

        assertCode(ErrorCode.NOT_FOUND, () -> service.update(ID, request(List.of("missing"))));

        when(logicalModelMapper.getByCode("gpt-6-luna")).thenReturn(entity("gpt-6-luna", "CHAT", 0));
        assertCode(ErrorCode.VALIDATION_ERROR, () -> service.update(ID, request(List.of("gpt-6-luna"))));

        when(logicalModelMapper.getByCode("gpt-6-luna")).thenReturn(entity("gpt-6-luna", "IMAGE", 1));
        assertCode(ErrorCode.VALIDATION_ERROR, () -> service.update(ID, request(List.of("gpt-6-luna"))));

        when(logicalModelMapper.getByCode("gpt-6-luna")).thenReturn(entity("gpt-6-luna", "CHAT", 1));
        when(logicalModelMapper.countCompatibilityPair("gpt-6-luna", CODE)).thenReturn(1L);
        assertCode(ErrorCode.CONFLICT, () -> service.update(ID, request(List.of("gpt-6-luna"))));

        verify(logicalModelMapper, never()).update(any());
    }

    @Test
    void deleteRejectsWhenCompatibilityReferencesExist() {
        when(logicalModelMapper.getById(ID)).thenReturn(entity(CODE, "CHAT", 0));
        when(logicalModelMapper.countMappingsByLogicalModelCode(CODE)).thenReturn(0L);
        when(externalModelMapper.countByLogicalModelId(ID)).thenReturn(0L);
        when(logicalModelMapper.countCompatibilitiesByModelCode(CODE)).thenReturn(1L);

        assertCode(ErrorCode.CONFLICT, () -> service.delete(ID));

        verify(logicalModelMapper, never()).logicalDelete(ID);
    }
}
