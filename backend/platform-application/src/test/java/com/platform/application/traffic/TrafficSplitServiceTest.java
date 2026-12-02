package com.platform.application.traffic;

import com.platform.application.validation.FieldConflictException;
import com.platform.application.validation.InvalidFieldException;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.EnvironmentTrafficSplitEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.EnvironmentTrafficSplitRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Enabled splits of one source environment must never total more than 100%, and a source has at most one rule per target. */
class TrafficSplitServiceTest {

    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID SOURCE = UUID.randomUUID();
    private static final UUID QA = UUID.randomUUID();
    private static final UUID FEATURE = UUID.randomUUID();
    private static final UUID STAGING = UUID.randomUUID();

    private EnvironmentTrafficSplitRepository splitRepository;
    private EnvironmentRepository environmentRepository;
    private TrafficSplitService service;
    private final List<EnvironmentTrafficSplitEntity> stored = new ArrayList<>();

    @BeforeEach
    void setUp() {
        splitRepository = mock(EnvironmentTrafficSplitRepository.class);
        environmentRepository = mock(EnvironmentRepository.class);
        service = new TrafficSplitService(splitRepository, environmentRepository);

        when(splitRepository.lockSourceEnvironment(SOURCE)).thenReturn(Optional.of(env(SOURCE, PROJECT)));
        when(environmentRepository.findById(QA)).thenReturn(Optional.of(env(QA, PROJECT)));
        when(environmentRepository.findById(FEATURE)).thenReturn(Optional.of(env(FEATURE, PROJECT)));
        when(environmentRepository.findById(STAGING)).thenReturn(Optional.of(env(STAGING, PROJECT)));
        when(splitRepository.findBySourceEnvironmentId(SOURCE)).thenReturn(stored);
        when(splitRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    private static EnvironmentEntity env(UUID id, UUID projectId) {
        return EnvironmentEntity.builder().id(id).projectId(projectId).name("e").branchName("e").build();
    }

    private EnvironmentTrafficSplitEntity storeSplit(UUID target, int percentage, boolean enabled) {
        EnvironmentTrafficSplitEntity split = EnvironmentTrafficSplitEntity.builder()
                .id(UUID.randomUUID()).sourceEnvironmentId(SOURCE).targetEnvironmentId(target)
                .percentage(percentage).enabled(enabled).build();
        stored.add(split);
        when(splitRepository.findById(split.getId())).thenReturn(Optional.of(split));
        return split;
    }

    @Test
    void createRejectsATotalAbove100WithAPercentageFieldError() {
        storeSplit(QA, 95, true);

        InvalidFieldException e = assertThrows(InvalidFieldException.class,
                () -> service.create(SOURCE, FEATURE, 50, true));
        assertEquals("percentage", e.field());
        assertTrue(e.getMessage().contains("145%"), e.getMessage());
        assertTrue(e.getMessage().contains("at most 5%"), e.getMessage());
        verify(splitRepository, never()).save(any());
    }

    @Test
    void createAllowsExactly100() {
        storeSplit(QA, 60, true);
        assertEquals(40, service.create(SOURCE, FEATURE, 40, true).percentage());
    }

    @Test
    void disabledSplitsDontCountAndADisabledCreateIsNeverRejectedForTotal() {
        storeSplit(QA, 95, false);
        assertEquals(50, service.create(SOURCE, FEATURE, 50, true).percentage());

        storeSplit(FEATURE, 90, true);
        assertEquals(80, service.create(SOURCE, STAGING, 80, false).percentage());
    }

    @Test
    void updateReplacesItsOwnStoredPercentageInTheTotal() {
        EnvironmentTrafficSplitEntity own = storeSplit(QA, 50, true);
        storeSplit(FEATURE, 40, true);

        assertEquals(60, service.update(SOURCE, own.getId(), QA, 60, true).percentage());
        InvalidFieldException e = assertThrows(InvalidFieldException.class,
                () -> service.update(SOURCE, own.getId(), QA, 61, true));
        assertEquals("percentage", e.field());
    }

    @Test
    void reEnablingASplitIsCheckedToo() {
        EnvironmentTrafficSplitEntity disabled = storeSplit(QA, 30, false);
        storeSplit(FEATURE, 80, true);

        assertThrows(InvalidFieldException.class, () -> service.update(SOURCE, disabled.getId(), QA, 30, true));
    }

    @Test
    void updateAndDeleteOfASplitFromAnotherSourceAre404() {
        UUID otherSource = UUID.randomUUID();
        when(splitRepository.lockSourceEnvironment(otherSource)).thenReturn(Optional.of(env(otherSource, PROJECT)));
        EnvironmentTrafficSplitEntity split = storeSplit(QA, 10, true);

        assertThrows(NoSuchElementException.class, () -> service.update(otherSource, split.getId(), QA, 10, true));
        assertThrows(NoSuchElementException.class, () -> service.delete(otherSource, split.getId()));
        verify(splitRepository, never()).deleteById(any());
    }

    @Test
    void targetMustBeAnotherEnvironmentOfTheSameProject() {
        UUID foreign = UUID.randomUUID();
        when(environmentRepository.findById(foreign)).thenReturn(Optional.of(env(foreign, UUID.randomUUID())));

        assertEquals("targetEnvironmentId",
                assertThrows(InvalidFieldException.class, () -> service.create(SOURCE, foreign, 10, true)).field());
        assertEquals("targetEnvironmentId",
                assertThrows(InvalidFieldException.class, () -> service.create(SOURCE, SOURCE, 10, true)).field());
        assertEquals("targetEnvironmentId",
                assertThrows(InvalidFieldException.class, () -> service.create(SOURCE, null, 10, true)).field());
    }

    @Test
    void percentageOutOfRangeIsAFieldError() {
        assertEquals("percentage",
                assertThrows(InvalidFieldException.class, () -> service.create(SOURCE, QA, 101, false)).field());
        assertEquals("percentage",
                assertThrows(InvalidFieldException.class, () -> service.create(SOURCE, QA, -1, false)).field());
    }

    @Test
    void createRejectsASecondRuleToTheSameTargetEvenWhenTheExistingOneIsDisabled() {
        storeSplit(QA, 10, false);

        FieldConflictException e = assertThrows(FieldConflictException.class, () -> service.create(SOURCE, QA, 5, false));
        assertEquals("targetEnvironmentId", e.field());
        verify(splitRepository, never()).save(any());
    }

    @Test
    void updateMayKeepItsOwnTargetButNotMoveOntoAnotherRulesTarget() {
        EnvironmentTrafficSplitEntity own = storeSplit(QA, 10, true);
        storeSplit(FEATURE, 10, true);

        assertEquals(QA, service.update(SOURCE, own.getId(), QA, 20, true).targetEnvironmentId());
        assertEquals("targetEnvironmentId", assertThrows(FieldConflictException.class,
                () -> service.update(SOURCE, own.getId(), FEATURE, 20, true)).field());
        assertEquals(STAGING, service.update(SOURCE, own.getId(), STAGING, 20, true).targetEnvironmentId());
    }
}
