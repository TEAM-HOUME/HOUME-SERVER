package or.sopt.houme.compare.application;

import or.sopt.houme.compare.application.dto.CompareJobResponse;
import or.sopt.houme.compare.application.filter.PriceSoftFilter;
import or.sopt.houme.compare.domain.CompareJob;
import or.sopt.houme.compare.domain.CoupangCandidate;
import or.sopt.houme.compare.domain.CurationCandidate;
import or.sopt.houme.compare.domain.JobStatus;
import or.sopt.houme.compare.domain.MarketplaceSearchKeywords;
import or.sopt.houme.compare.domain.OriginalProduct;
import or.sopt.houme.compare.domain.SimilarProduct;
import or.sopt.houme.compare.domain.port.out.CompareJobStorePort;
import or.sopt.houme.compare.domain.port.out.CoupangSearchPort;
import or.sopt.houme.compare.domain.port.out.CurationProductSearchPort;
import or.sopt.houme.compare.domain.port.out.EbayProductPort;
import or.sopt.houme.compare.domain.port.out.EbaySearchPort;
import or.sopt.houme.compare.domain.port.out.EmbeddingPort;
import or.sopt.houme.compare.domain.port.out.KeywordTranslationPort;
import or.sopt.houme.domain.coupang.service.CoupangPriorityKeywordQueueService;
import or.sopt.houme.furniture.domain.port.out.FurnitureRepositoryPort;
import or.sopt.houme.global.api.ErrorCode;
import or.sopt.houme.global.api.handler.CompareException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class EbayPipelineServiceTest {

    private static final String ORIGINAL_TITLE = "패브릭 3인용 소파";
    private static final String ORIGINAL_IMAGE_URL = "https://shop.example.com/sofa.jpg";
    private static final double ORIGINAL_PRICE = 300_000.0;
    private static final String COUPANG_KEYWORD = "패브릭 소파";

    /** 원본 벡터와 같은 방향(유사도 1) / 직교(유사도 0) */
    private static final List<Double> SAME = List.of(1.0, 0.0);
    private static final List<Double> ORTHOGONAL = List.of(0.0, 1.0);

    private EbaySearchPort ebaySearchPort;
    private EmbeddingPort embeddingPort;
    private EbayProductPort catalogPort;
    private CoupangSearchPort coupangSearchPort;
    private CurationProductSearchPort curationSearchPort;
    private CompareJobStorePort jobStore;
    private EbayPipelineService service;

    @BeforeEach
    void setUp() {
        ebaySearchPort = mock(EbaySearchPort.class);
        KeywordTranslationPort keywordTranslator = mock(KeywordTranslationPort.class);
        embeddingPort = mock(EmbeddingPort.class);
        catalogPort = mock(EbayProductPort.class);
        coupangSearchPort = mock(CoupangSearchPort.class);
        curationSearchPort = mock(CurationProductSearchPort.class);
        jobStore = mock(CompareJobStorePort.class);
        FurnitureRepositoryPort furnitureRepositoryPort = mock(FurnitureRepositoryPort.class);

        service = new EbayPipelineService(
                ebaySearchPort,
                keywordTranslator,
                embeddingPort,
                new PriceSoftFilter(),
                catalogPort,
                coupangSearchPort,
                curationSearchPort,
                new EbayPipelineUtils(),
                jobStore,
                furnitureRepositoryPort,
                mock(CoupangPriorityKeywordQueueService.class)
        );
        ReflectionTestUtils.setField(service, "topN", 7);
        ReflectionTestUtils.setField(service, "minSimilarity", 0.35);

        when(furnitureRepositoryPort.findAllWithType()).thenReturn(List.of());
        when(keywordTranslator.translateToMarketplaceKeywords(anyString(), any()))
                .thenReturn(new MarketplaceSearchKeywords("fabric sofa", COUPANG_KEYWORD, 1L));
        when(ebaySearchPort.search(anyString(), anyInt())).thenReturn(List.of());
    }

    @Test
    @DisplayName("원본 사진 임베딩이 실패하면 결과 0건(DONE)이 아니라 FAILED(50205)로 끝내고 이후 조회를 하지 않는다")
    void failsWhenOriginalImageEmbeddingFails() {
        CompareJob job = jobWithImage(ORIGINAL_IMAGE_URL);
        when(embeddingPort.embedImageUrl(ORIGINAL_IMAGE_URL))
                .thenThrow(new CompareException(ErrorCode.COMPARE_EMBEDDING_FAILED));

        service.runAsync(job);

        assertThat(job.getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(job.getErrorCode()).isEqualTo(ErrorCode.COMPARE_ORIGINAL_IMAGE_UNAVAILABLE);
        verify(embeddingPort, never()).embedText(anyString());
        verifyNoInteractions(coupangSearchPort, curationSearchPort, catalogPort);
        verify(jobStore, atLeastOnce()).save(job);
    }

    @Test
    @DisplayName("원본 사진 주소가 없으면 임베딩을 시도하지 않고 FAILED(50205)로 끝낸다")
    void failsWhenOriginalImageUrlIsMissing() {
        CompareJob job = jobWithImage(null);

        service.runAsync(job);

        assertThat(job.getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(job.getErrorCode()).isEqualTo(ErrorCode.COMPARE_ORIGINAL_IMAGE_UNAVAILABLE);
        verify(embeddingPort, never()).embedImageUrl(anyString());
        verify(embeddingPort, never()).embedText(anyString());
        verifyNoInteractions(coupangSearchPort, curationSearchPort, catalogPort);
    }

    @Test
    @DisplayName("원본 사진은 정상인데 모든 후보가 통과선 미만이면 DONE 0건을 그대로 유지한다")
    void keepsDoneWithNoResultsWhenAllCandidatesAreBelowThreshold() {
        CompareJob job = jobWithImage(ORIGINAL_IMAGE_URL);
        originalEmbeddingsSucceed();
        // 사진 유사도 0.3, 상품명 유사도 0 → 0.7 * 0.3 = 0.21 < 0.35
        List<Double> weaklySimilar = List.of(0.3, Math.sqrt(1 - 0.3 * 0.3));
        when(coupangSearchPort.findCandidatesByKeyword(COUPANG_KEYWORD))
                .thenReturn(List.of(coupang(1L, ORTHOGONAL, ORTHOGONAL)));
        when(curationSearchPort.findCandidates(null))
                .thenReturn(List.of(curation(10L, ORTHOGONAL, weaklySimilar)));

        service.runAsync(job);

        assertThat(job.getStatus()).isEqualTo(JobStatus.DONE);
        assertThat(job.getErrorCode()).isNull();
        assertThat(job.getSimilarProducts()).isEmpty();
    }

    @Test
    @DisplayName("원본 사진이 정상이고 통과 후보가 있으면 DONE으로 끝내고 점수 내림차순으로 정렬한다")
    void returnsPassingCandidatesInDescendingScoreOrder() {
        CompareJob job = jobWithImage(ORIGINAL_IMAGE_URL);
        originalEmbeddingsSucceed();
        when(coupangSearchPort.findCandidatesByKeyword(COUPANG_KEYWORD)).thenReturn(List.of(
                coupang(1L, ORTHOGONAL, SAME),   // 0.7 * 1 + 0.3 * 0 = 0.7
                coupang(2L, SAME, ORTHOGONAL)    // 0.7 * 0 + 0.3 * 1 = 0.3 → 탈락
        ));
        when(curationSearchPort.findCandidates(null))
                .thenReturn(List.of(curation(10L, SAME, SAME)));   // 0.7 * 1 + 0.3 * 1 = 1.0

        service.runAsync(job);

        assertThat(job.getStatus()).isEqualTo(JobStatus.DONE);
        List<SimilarProduct> results = job.getSimilarProducts();
        assertThat(results).extracting(SimilarProduct::source).containsExactly("RAW", "COUPANG");
        assertThat(results).extracting(SimilarProduct::productId).containsExactly("10", "1");
        assertThat(results.get(0).similarityScore()).isCloseTo(1.0, within(1e-9));
        assertThat(results.get(1).similarityScore()).isCloseTo(0.7, within(1e-9));
    }

    @Test
    @DisplayName("통과선이 상품명 가중치 이하이면 원본 사진이 실패해도 상품명 점수로 계속 진행한다")
    void continuesWithTitleScoreWhenThresholdIsReachableWithoutImage() {
        ReflectionTestUtils.setField(service, "minSimilarity", 0.2);
        CompareJob job = jobWithImage(ORIGINAL_IMAGE_URL);
        when(embeddingPort.embedImageUrl(ORIGINAL_IMAGE_URL))
                .thenThrow(new CompareException(ErrorCode.COMPARE_EMBEDDING_FAILED));
        when(embeddingPort.embedText(ORIGINAL_TITLE)).thenReturn(SAME);
        when(coupangSearchPort.findCandidatesByKeyword(COUPANG_KEYWORD)).thenReturn(List.of());
        when(curationSearchPort.findCandidates(null))
                .thenReturn(List.of(curation(10L, SAME, SAME)));   // 사진 점수 0, 0.3 * 1 = 0.3 ≥ 0.2

        service.runAsync(job);

        assertThat(job.getStatus()).isEqualTo(JobStatus.DONE);
        assertThat(job.getSimilarProducts()).hasSize(1);
        assertThat(job.getSimilarProducts().get(0).similarityScore()).isCloseTo(0.3, within(1e-9));
    }

    @Test
    @DisplayName("원본 사진 실패로 끝난 job은 응답에 FAILED와 50205를 담고 result는 비운다")
    void exposesFailureCodeInJobResponse() {
        CompareJob job = jobWithImage(null);

        service.runAsync(job);
        CompareJobResponse response = CompareJobResponse.from(job);

        assertThat(response.status()).isEqualTo("FAILED");
        assertThat(response.errorCode()).isEqualTo(50205);
        assertThat(response.errorMessage())
                .isEqualTo(ErrorCode.COMPARE_ORIGINAL_IMAGE_UNAVAILABLE.getMsg());
        assertThat(response.result()).isNull();
        assertThat(response.originalProduct()).isNotNull();
    }

    private CompareJob jobWithImage(String imageUrl) {
        CompareJob job = new CompareJob("job-1", "https://shop.example.com/products/1");
        job.setOriginalProduct(OriginalProduct.of(ORIGINAL_TITLE, imageUrl, ORIGINAL_PRICE, null, null));
        return job;
    }

    private void originalEmbeddingsSucceed() {
        when(embeddingPort.embedImageUrl(ORIGINAL_IMAGE_URL)).thenReturn(SAME);
        when(embeddingPort.embedText(ORIGINAL_TITLE)).thenReturn(SAME);
    }

    private CoupangCandidate coupang(Long id, List<Double> titleEmbedding, List<Double> imageEmbedding) {
        return new CoupangCandidate(id, "쿠팡 소파 " + id, "https://img.example.com/c" + id + ".jpg",
                ORIGINAL_PRICE, "https://www.coupang.com/vp/products/" + id, titleEmbedding, imageEmbedding);
    }

    private CurationCandidate curation(Long id, List<Double> titleEmbedding, List<Double> imageEmbedding) {
        return new CurationCandidate(id, "RAW", "자체 소파 " + id, "https://img.example.com/r" + id + ".jpg",
                ORIGINAL_PRICE, "https://houme.example.com/products/" + id, titleEmbedding, imageEmbedding, "하우미");
    }
}
