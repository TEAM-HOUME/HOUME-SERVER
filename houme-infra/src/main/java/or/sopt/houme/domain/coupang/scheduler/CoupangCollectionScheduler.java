package or.sopt.houme.domain.coupang.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import or.sopt.houme.coupang.domain.CoupangProductSearchResult;
import or.sopt.houme.domain.coupang.client.CoupangPartnersClient;
import or.sopt.houme.domain.coupang.client.CoupangPartnersClientException;
import or.sopt.houme.domain.coupang.service.CoupangBatchProperties;
import or.sopt.houme.domain.coupang.service.CoupangCollectionJobService;
import or.sopt.houme.domain.coupang.service.CoupangProductImageEmbeddingService;
import or.sopt.houme.domain.coupang.service.CoupangProductTitleEmbeddingService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/**
 * 단일 서버에서 7분 간격으로 DB 영속 Job Queue의 작업 하나를 처리합니다.
 * 외부 API 호출은 트랜잭션 밖에서 수행하고 결과 저장만 별도 짧은 트랜잭션으로 처리합니다.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class CoupangCollectionScheduler {

    private final CoupangCollectionJobService collectionJobService;
    private final CoupangProductImageEmbeddingService productImageEmbeddingService;
    private final CoupangProductTitleEmbeddingService productTitleEmbeddingService;
    private final CoupangPartnersClient coupangPartnersClient;
    private final CoupangBatchProperties batchProperties;

    @Scheduled(fixedDelayString = "${coupang.batch.execution-delay-ms:420000}")
    public void collectOneKeyword() {
        if (!batchProperties.isCoupangCollectionBatchEnabled()) {
            return;
        }

        int recoveredJobCount = collectionJobService.recoverExpiredRunningJobs();
        if (recoveredJobCount > 0) {
            log.warn("장시간 RUNNING 상태였던 쿠팡 수집 Job을 복구했습니다. count={}", recoveredJobCount);
        }

        Optional<CoupangCollectionJobService.ClaimedCoupangJob> claimedJob = collectionJobService.claimNextJob();
        if (claimedJob.isEmpty()) {
            return;
        }

        CoupangCollectionJobService.ClaimedCoupangJob job = claimedJob.get();
        try {
            List<CoupangProductSearchResult> products = coupangPartnersClient.searchProducts(
                    job.keyword(), batchProperties.getSearchLimit()
            );
            List<CoupangCollectionJobService.CoupangProductImageEmbeddingTarget> embeddingTargets =
                    collectionJobService.completeJob(job.jobId(), products);
            productImageEmbeddingService.embedAndSaveImages(embeddingTargets);
            embedMissingTitles();
            log.info("쿠팡 상품 수집 완료: keyword={}, resultCount={}", job.keyword(), products.size());
        } catch (CoupangPartnersClientException e) {
            collectionJobService.failAndReturnToQueueTail(job.jobId(), "COUPANG_API_ERROR", e.getMessage());
            log.warn("쿠팡 상품 수집 실패: keyword={}", job.keyword(), e);
        } catch (Exception e) {
            collectionJobService.failAndReturnToQueueTail(job.jobId(), "COUPANG_BATCH_ERROR", e.getMessage());
            log.error("쿠팡 배치 처리 중 예기치 못한 오류: keyword={}", job.keyword(), e);
        }
    }

    /**
     * 상품명 임베딩 실패가 이미 끝난 수집 Job을 실패로 되돌리지 않도록 여기서 예외를 끊는다.
     */
    private void embedMissingTitles() {
        try {
            int embeddedCount = productTitleEmbeddingService.embedMissingTitles(
                    batchProperties.getTitleEmbeddingBatchSize()
            );
            if (embeddedCount > 0) {
                log.info("쿠팡 상품명 임베딩 완료: embeddedCount={}", embeddedCount);
            }
        } catch (Exception e) {
            log.warn("쿠팡 상품명 임베딩 배치 실패", e);
        }
    }
}
