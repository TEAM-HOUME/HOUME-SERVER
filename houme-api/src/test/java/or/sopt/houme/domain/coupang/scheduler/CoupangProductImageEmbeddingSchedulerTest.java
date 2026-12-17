package or.sopt.houme.domain.coupang.scheduler;

import or.sopt.houme.domain.coupang.service.CoupangBatchProperties;
import or.sopt.houme.domain.coupang.service.CoupangProductImageEmbeddingService;
import or.sopt.houme.domain.coupang.service.CoupangProductTitleEmbeddingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class CoupangProductImageEmbeddingSchedulerTest {

    private CoupangProductImageEmbeddingService imageEmbeddingService;
    private CoupangProductTitleEmbeddingService titleEmbeddingService;
    private CoupangBatchProperties batchProperties;
    private CoupangProductImageEmbeddingScheduler scheduler;

    @BeforeEach
    void setUp() {
        imageEmbeddingService = mock(CoupangProductImageEmbeddingService.class);
        titleEmbeddingService = mock(CoupangProductTitleEmbeddingService.class);
        batchProperties = new CoupangBatchProperties();
        scheduler = new CoupangProductImageEmbeddingScheduler(
                imageEmbeddingService, titleEmbeddingService, batchProperties
        );
    }

    @Test
    @DisplayName("coupang.batch.enabled=false이면 이미지·상품명 임베딩을 모두 호출하지 않는다")
    void doesNothingWhenBatchIsDisabled() {
        batchProperties.setEnabled(false);

        scheduler.retryMissingImageEmbeddings();

        verifyNoInteractions(imageEmbeddingService, titleEmbeddingService);
    }

    @Test
    @DisplayName("배치가 켜져 있으면 이미지 임베딩 재시도 뒤에 상품명 임베딩을 이어서 실행한다")
    void runsTitleEmbeddingAfterImageEmbedding() {
        batchProperties.setEnabled(true);

        scheduler.retryMissingImageEmbeddings();

        InOrder order = inOrder(imageEmbeddingService, titleEmbeddingService);
        order.verify(imageEmbeddingService).embedMissingImages(10);
        order.verify(titleEmbeddingService).embedMissingTitles(100);
    }
}
