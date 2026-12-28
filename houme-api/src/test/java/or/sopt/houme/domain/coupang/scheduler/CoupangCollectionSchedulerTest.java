package or.sopt.houme.domain.coupang.scheduler;

import or.sopt.houme.domain.coupang.client.CoupangPartnersClient;
import or.sopt.houme.domain.coupang.service.CoupangBatchProperties;
import or.sopt.houme.domain.coupang.service.CoupangCollectionJobService;
import or.sopt.houme.domain.coupang.service.CoupangProductImageEmbeddingService;
import or.sopt.houme.domain.coupang.service.CoupangProductTitleEmbeddingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CoupangCollectionSchedulerTest {

    private static final String KEYWORD = "패브릭 소파";

    private CoupangCollectionJobService collectionJobService;
    private CoupangProductImageEmbeddingService imageEmbeddingService;
    private CoupangProductTitleEmbeddingService titleEmbeddingService;
    private CoupangPartnersClient partnersClient;
    private CoupangBatchProperties batchProperties;
    private CoupangCollectionScheduler scheduler;

    @BeforeEach
    void setUp() {
        collectionJobService = mock(CoupangCollectionJobService.class);
        imageEmbeddingService = mock(CoupangProductImageEmbeddingService.class);
        titleEmbeddingService = mock(CoupangProductTitleEmbeddingService.class);
        partnersClient = mock(CoupangPartnersClient.class);
        batchProperties = new CoupangBatchProperties();
        scheduler = new CoupangCollectionScheduler(
                collectionJobService, imageEmbeddingService, titleEmbeddingService, partnersClient, batchProperties
        );
    }

    @Test
    @DisplayName("coupang.batch.enabled=false이면 수집도 상품명 임베딩도 호출하지 않는다")
    void doesNothingWhenBatchIsDisabled() {
        batchProperties.setEnabled(false);

        scheduler.collectOneKeyword();

        verifyNoInteractions(collectionJobService, imageEmbeddingService, titleEmbeddingService, partnersClient);
    }

    @Test
    @DisplayName("수집과 이미지 임베딩이 끝나면 상품명 임베딩을 이어서 실행한다")
    void runsTitleEmbeddingAfterCollection() {
        claimOneJob();

        scheduler.collectOneKeyword();

        verify(titleEmbeddingService).embedMissingTitles(100);
    }

    @Test
    @DisplayName("상품명 임베딩 배치가 실패해도 이미 끝난 수집 Job을 실패로 되돌리지 않는다")
    void doesNotFailCollectionJobWhenTitleEmbeddingFails() {
        claimOneJob();
        when(titleEmbeddingService.embedMissingTitles(100)).thenThrow(new RuntimeException("DB 오류"));

        assertThatCode(() -> scheduler.collectOneKeyword()).doesNotThrowAnyException();

        verify(collectionJobService, never()).failAndReturnToQueueTail(anyLong(), anyString(), any());
    }

    private void claimOneJob() {
        batchProperties.setEnabled(true);
        when(collectionJobService.claimNextJob())
                .thenReturn(Optional.of(new CoupangCollectionJobService.ClaimedCoupangJob(1L, 2L, KEYWORD)));
        when(partnersClient.searchProducts(KEYWORD, 10)).thenReturn(List.of());
        when(collectionJobService.completeJob(1L, List.of())).thenReturn(List.of());
    }
}
