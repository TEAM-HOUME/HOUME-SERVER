package or.sopt.houme.domain.coupang.service;

import or.sopt.houme.compare.domain.port.out.EmbeddingPort;
import or.sopt.houme.coupang.domain.CoupangProductSearchResult;
import or.sopt.houme.domain.coupang.model.entity.CoupangProductJpaEntity;
import or.sopt.houme.domain.coupang.repository.CoupangProductJpaRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CoupangProductTitleEmbeddingServiceTest {

    @Mock
    private EmbeddingPort embeddingPort;
    @Mock
    private CoupangProductJpaRepository productRepository;
    @InjectMocks
    private CoupangProductTitleEmbeddingService titleEmbeddingService;

    @Test
    @DisplayName("상품명 임베딩이 비어 있는 상품을 조회해 기존 이미지 임베딩과 같은 형식으로 저장한다")
    void embedsAndSavesMissingTitles() {
        CoupangProductJpaEntity product = product(1L, "테스트 소파");
        when(productRepository.findProductsNeedingTitleEmbedding(anyLong(), any(Pageable.class)))
                .thenReturn(List.of(product))
                .thenReturn(List.of());
        when(embeddingPort.embedText("테스트 소파")).thenReturn(List.of(0.1, 0.2));
        when(productRepository.findById(1L)).thenReturn(Optional.of(product));

        int embeddedCount = titleEmbeddingService.embedMissingTitles(10);

        assertThat(embeddedCount).isEqualTo(1);
        assertThat(product.getTitleEmbedding()).isEqualTo("[0.1, 0.2]");
        verify(productRepository).save(product);
    }

    @Test
    @DisplayName("한 상품의 임베딩이 실패해도 건너뛰고 다음 상품을 계속 처리한다")
    void skipsFailedProductAndContinues() {
        CoupangProductJpaEntity failing = product(1L, "소파 A");
        CoupangProductJpaEntity succeeding = product(2L, "소파 B");
        when(productRepository.findProductsNeedingTitleEmbedding(anyLong(), any(Pageable.class)))
                .thenReturn(List.of(failing, succeeding))
                .thenReturn(List.of());
        when(embeddingPort.embedText("소파 A")).thenThrow(new RuntimeException("Gemini 오류"));
        when(embeddingPort.embedText("소파 B")).thenReturn(List.of(0.1, 0.2));
        when(productRepository.findById(2L)).thenReturn(Optional.of(succeeding));

        int embeddedCount = titleEmbeddingService.embedMissingTitles(10);

        assertThat(embeddedCount).isEqualTo(1);
        assertThat(failing.getTitleEmbedding()).isNull();
        assertThat(succeeding.getTitleEmbedding()).isEqualTo("[0.1, 0.2]");
        verify(productRepository, never()).save(failing);
        verify(productRepository).save(succeeding);
        // 실패한 상품이 있어도 커서는 마지막으로 읽은 id 다음부터 이어진다.
        verify(productRepository).findProductsNeedingTitleEmbedding(eq(2L), any(Pageable.class));
    }

    @Test
    @DisplayName("한 번에 처리하는 상품 수는 limit을 넘지 않는다")
    void doesNotExceedLimit() {
        CoupangProductJpaEntity product = product(1L, "테스트 소파");
        when(productRepository.findProductsNeedingTitleEmbedding(anyLong(), any(Pageable.class)))
                .thenReturn(List.of(product));
        when(embeddingPort.embedText("테스트 소파")).thenReturn(List.of(0.1, 0.2));
        when(productRepository.findById(1L)).thenReturn(Optional.of(product));

        titleEmbeddingService.embedMissingTitles(1);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(productRepository, times(1)).findProductsNeedingTitleEmbedding(eq(0L), pageable.capture());
        assertThat(pageable.getValue().getPageSize()).isEqualTo(1);
    }

    @Test
    @DisplayName("임베딩하는 사이 상품명이 바뀐 상품은 저장하지 않는다")
    void doesNotSaveWhenNameChangedMeanwhile() {
        CoupangProductJpaEntity loaded = product(1L, "테스트 소파");
        CoupangProductJpaEntity renamed = product(1L, "테스트 소파 리뉴얼");
        when(productRepository.findProductsNeedingTitleEmbedding(anyLong(), any(Pageable.class)))
                .thenReturn(List.of(loaded))
                .thenReturn(List.of());
        when(embeddingPort.embedText("테스트 소파")).thenReturn(List.of(0.1, 0.2));
        when(productRepository.findById(1L)).thenReturn(Optional.of(renamed));

        int embeddedCount = titleEmbeddingService.embedMissingTitles(10);

        assertThat(embeddedCount).isZero();
        assertThat(renamed.getTitleEmbedding()).isNull();
        verify(productRepository, never()).save(any(CoupangProductJpaEntity.class));
    }

    @Test
    @DisplayName("임베딩 결과가 비어 있으면 저장하지 않아 다음 배치에서 다시 대상이 된다")
    void doesNotSaveEmptyEmbedding() {
        CoupangProductJpaEntity product = product(1L, "테스트 소파");
        when(productRepository.findProductsNeedingTitleEmbedding(anyLong(), any(Pageable.class)))
                .thenReturn(List.of(product))
                .thenReturn(List.of());
        when(embeddingPort.embedText("테스트 소파")).thenReturn(List.of());

        int embeddedCount = titleEmbeddingService.embedMissingTitles(10);

        assertThat(embeddedCount).isZero();
        assertThat(product.needsTitleEmbedding()).isTrue();
        verify(productRepository, never()).findById(anyLong());
        verify(productRepository, never()).save(any(CoupangProductJpaEntity.class));
    }

    @Test
    @DisplayName("임베딩이 5건 연속 실패하면 남은 상품을 시도하지 않고 이번 회차를 중단한다")
    void stopsAfterConsecutiveFailures() {
        List<CoupangProductJpaEntity> products = products(6);
        when(productRepository.findProductsNeedingTitleEmbedding(anyLong(), any(Pageable.class)))
                .thenReturn(products);
        when(embeddingPort.embedText(anyString())).thenThrow(new RuntimeException("Gemini 오류"));

        int embeddedCount = titleEmbeddingService.embedMissingTitles(100);

        assertThat(embeddedCount).isZero();
        verify(embeddingPort, times(5)).embedText(anyString());
        verify(productRepository, times(1)).findProductsNeedingTitleEmbedding(anyLong(), any(Pageable.class));
    }

    @Test
    @DisplayName("실패 사이에 성공이 끼면 연속 실패로 세지 않고 끝까지 진행한다")
    void resetsFailureCountAfterSuccess() {
        List<CoupangProductJpaEntity> products = products(9);
        when(productRepository.findProductsNeedingTitleEmbedding(anyLong(), any(Pageable.class)))
                .thenReturn(products)
                .thenReturn(List.of());
        // 1~4번 실패, 5번 성공, 6~9번 실패 → 연속 실패는 최대 4건
        when(embeddingPort.embedText(anyString())).thenAnswer(invocation -> {
            if ("소파 5".equals(invocation.getArgument(0))) {
                return List.of(0.1, 0.2);
            }
            throw new RuntimeException("Gemini 오류");
        });
        when(productRepository.findById(5L)).thenReturn(Optional.of(products.get(4)));

        int embeddedCount = titleEmbeddingService.embedMissingTitles(100);

        assertThat(embeddedCount).isEqualTo(1);
        verify(embeddingPort, times(9)).embedText(anyString());
    }

    private List<CoupangProductJpaEntity> products(int count) {
        return LongStream.rangeClosed(1, count)
                .mapToObj(id -> product(id, "소파 " + id))
                .toList();
    }

    private CoupangProductJpaEntity product(Long id, String name) {
        CoupangProductJpaEntity product = CoupangProductJpaEntity.from(new CoupangProductSearchResult(
                String.valueOf(id), name, new BigDecimal("10000"), BigDecimal.ZERO, "https://image", "https://product"
        ));
        ReflectionTestUtils.setField(product, "id", id);
        return product;
    }
}
