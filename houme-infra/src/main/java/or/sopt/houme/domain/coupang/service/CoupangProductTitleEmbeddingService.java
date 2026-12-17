package or.sopt.houme.domain.coupang.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import or.sopt.houme.compare.domain.port.out.EmbeddingPort;
import or.sopt.houme.domain.coupang.model.entity.CoupangProductJpaEntity;
import or.sopt.houme.domain.coupang.repository.CoupangProductJpaRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@RequiredArgsConstructor
@Slf4j
public class CoupangProductTitleEmbeddingService {

    private static final int PAGE_SIZE = 50;

    private final EmbeddingPort embeddingPort;
    private final CoupangProductJpaRepository productRepository;

    /**
     * 상품명 임베딩이 비어 있는 상품을 id 순서로 최대 limit 건까지 채운다.
     *
     * @return 임베딩을 저장한 상품 수
     */
    public int embedMissingTitles(int limit) {
        int attemptedCount = 0;
        int embeddedCount = 0;
        long lastId = 0;
        while (attemptedCount < limit) {
            int fetchSize = Math.min(PAGE_SIZE, limit - attemptedCount);
            List<CoupangProductJpaEntity> products =
                    productRepository.findProductsNeedingTitleEmbedding(lastId, PageRequest.of(0, fetchSize));
            if (products.isEmpty()) {
                break;
            }

            lastId = products.get(products.size() - 1).getId(); // 실패해도 커서 전진 → 이후 상품 차단 방지
            attemptedCount += products.size();
            for (CoupangProductJpaEntity product : products) {
                if (embedAndSaveTitle(product.getId(), product.getName())) {
                    embeddedCount++;
                }
            }
        }
        return embeddedCount;
    }

    /**
     * Gemini 호출은 트랜잭션 밖에서 수행하고, 저장 직전에 다시 조회해 그 사이 상품명이 바뀐 상품은 건너뛴다.
     * 개별 상품의 실패는 다음 배치에서 재시도한다.
     */
    private boolean embedAndSaveTitle(Long productId, String name) {
        try {
            List<Double> embedding = embeddingPort.embedText(name);
            if (embedding == null || embedding.isEmpty()) {
                // 빈 벡터를 저장하면 "[]"가 채워진 것으로 취급되어 다시 시도되지 않는다.
                log.warn("쿠팡 상품명 임베딩 결과가 비어 있어 저장하지 않음: productId={}", productId);
                return false;
            }
            return productRepository.findById(productId)
                    .filter(product -> name.equals(product.getName()))
                    .filter(CoupangProductJpaEntity::needsTitleEmbedding)
                    .map(product -> {
                        product.updateTitleEmbedding(embedding);
                        productRepository.save(product);
                        return true;
                    })
                    .orElse(false);
        } catch (Exception e) {
            log.warn("쿠팡 상품명 임베딩 실패: productId={}", productId, e);
            return false;
        }
    }
}
