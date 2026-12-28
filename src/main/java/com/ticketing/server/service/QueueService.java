package com.ticketing.server.service;

import com.ticketing.server.dto.QueueResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RScoredSortedSet;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Collection;

/**
 * 공연별 대기열.
 *
 * Redis Sorted Set 두 개를 쓰고, 점수에는 들어온 시각(ms)을 넣는다.
 * - waiting: 순서를 기다리는 사람
 * - active : 입장해서 좌석을 고르는 사람. 입장 후 ACTIVE_TTL이 지나면 자리를 비운다.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class QueueService {

    /** 동시에 입장할 수 있는 인원 */
    public static final int ACTIVE_LIMIT = 500;
    /** 입장한 뒤 예매를 마쳐야 하는 시간 */
    public static final Duration ACTIVE_TTL = Duration.ofMinutes(5);

    public static final String WAITING_QUEUE_KEY = "queue:waiting:event:";
    public static final String ACTIVE_QUEUE_KEY = "queue:active:event:";

    private final RedissonClient redissonClient;

    public QueueResponse joinQueue(Long eventId, Long userId) {
        // 1. 이미 입장했고 시간이 남아 있으면 그대로 통과
        if (isAllowedToReserve(eventId, userId)) {
            return new QueueResponse("ACTIVE", 0L);
        }

        RScoredSortedSet<Long> waitingQueue = waiting(eventId);
        RScoredSortedSet<Long> activeQueue = active(eventId);

        // 2. 기다리는 사람이 없고 자리가 있을 때만 바로 입장 (새로 온 사람의 새치기 방지)
        if (waitingQueue.isEmpty() && countActive(activeQueue) < ACTIVE_LIMIT) {
            activeQueue.add(System.currentTimeMillis(), userId);
            log.info("🚀 [하이패스] 유저 {} 즉시 입장 (공연 {})", userId, eventId);
            return new QueueResponse("ACTIVE", 0L);
        }

        // 3. 대기열 진입 (이미 있으면 기존 순번 유지)
        if (waitingQueue.addIfAbsent(System.currentTimeMillis(), userId)) {
            log.info("⏳ [대기열 진입] 유저 {} (공연 {})", userId, eventId);
        }

        Integer rank = waitingQueue.rank(userId);
        return new QueueResponse("WAITING", (rank != null) ? rank.longValue() + 1 : 1L);
    }

    /**
     * 시간이 지난 사람을 내보내고, 빈 자리만큼 앞에서부터 입장시킨다. (한 번에 최대 maxCount명)
     * 서버 두 대의 스케줄러가 겹쳐 정원보다 많이 들이지 않도록 락을 잡은 서버만 실행한다.
     */
    public void letUsersEnter(Long eventId, int maxCount) {
        RLock lock = redissonClient.getLock("lock:queue:event:" + eventId);
        if (!lock.tryLock()) return;

        try {
            RScoredSortedSet<Long> waitingQueue = waiting(eventId);
            RScoredSortedSet<Long> activeQueue = active(eventId);

            activeQueue.removeRangeByScore(Double.NEGATIVE_INFINITY, true, expiredBefore(), true);

            int count = Math.min(maxCount, ACTIVE_LIMIT - activeQueue.size());
            if (count <= 0) return;

            Collection<Long> usersToEnter = waitingQueue.valueRange(0, count - 1);
            for (Long userId : usersToEnter) {
                activeQueue.add(System.currentTimeMillis(), userId);
                waitingQueue.remove(userId);
                log.info("🎉 [입장 승인] 유저 {} -> 공연 {} 예매 시작!", userId, eventId);
            }
        } finally {
            lock.unlock();
        }
    }

    /** 입장했고 아직 시간이 남아 있는지 */
    public boolean isAllowedToReserve(Long eventId, Long userId) {
        Double enteredAt = active(eventId).getScore(userId);
        return enteredAt != null && enteredAt > expiredBefore();
    }

    public void exitActiveQueue(Long eventId, Long userId) {
        active(eventId).remove(userId);
        log.info("🚪 [QUEUE_EXIT] 유저 {} 님 대기열 퇴장 처리", userId);
    }

    private int countActive(RScoredSortedSet<Long> activeQueue) {
        return activeQueue.count(expiredBefore(), false, Double.POSITIVE_INFINITY, true);
    }

    private double expiredBefore() {
        return System.currentTimeMillis() - ACTIVE_TTL.toMillis();
    }

    private RScoredSortedSet<Long> waiting(Long eventId) {
        return redissonClient.getScoredSortedSet(WAITING_QUEUE_KEY + eventId);
    }

    private RScoredSortedSet<Long> active(Long eventId) {
        return redissonClient.getScoredSortedSet(ACTIVE_QUEUE_KEY + eventId);
    }
}
