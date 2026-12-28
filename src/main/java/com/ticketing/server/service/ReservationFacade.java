package com.ticketing.server.service;

import com.ticketing.server.repository.ReservationRepository;
import lombok.RequiredArgsConstructor;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;

/**
 * 예매·취소·변경 앞에서 Redis 분산 락을 잡는다.
 *
 * - 좌석 락: 같은 좌석을 두 사람이 동시에 예매하지 못하게 한다.
 * - 회원 락: 같은 회원의 요청이 겹쳐 포인트가 잘못 계산되거나 두 번 환불되지 않게 한다.
 *
 * 락은 트랜잭션 바깥에서 잡는다. DB에 저장이 끝난 뒤 풀어야 다음 요청이 바뀐 상태를 읽는다.
 */
@Component
@RequiredArgsConstructor
public class ReservationFacade {

    private static final long LOCK_WAIT_SECONDS = 10;

    private final RedissonClient redissonClient;
    private final ReservationService reservationService;
    private final AdminService adminService;
    private final QueueService queueService;
    private final ReservationRepository reservationRepository;

    public void reserveSeatWithLock(Long eventId, Long seatId, Long userId) {
        withLock(() -> {
            // 락을 기다리는 동안 입장 시간이 끝났을 수 있으므로 다시 확인한다.
            if (!queueService.isAllowedToReserve(eventId, userId)) {
                throw new RuntimeException("입장 시간이 지났습니다. 대기열부터 다시 진행해주세요.");
            }
            reservationService.reserveSeat(eventId, seatId, userId);
        }, userKey(userId), seatKey(seatId));
    }

    public void cancelWithLock(Long reservationId, Long userId) {
        withLock(() -> reservationService.cancelReservation(reservationId, userId), userKey(userId));
    }

    public void changeSeatWithLock(Long reservationId, Long newSeatId, Long userId) {
        withLock(() -> reservationService.changeSeat(reservationId, newSeatId, userId),
                userKey(userId), seatKey(newSeatId));
    }

    public void forceCancelWithLock(Long reservationId, Long adminUserId) {
        Long ownerId = reservationRepository.findOwnerId(reservationId)
                .orElseThrow(() -> new RuntimeException("예매를 찾을 수 없습니다."));
        withLock(() -> adminService.forceCancelReservation(reservationId, adminUserId), userKey(ownerId));
    }

    private void withLock(Runnable task, String... keys) {
        RLock lock = redissonClient.getMultiLock(
                Arrays.stream(keys).map(redissonClient::getLock).toArray(RLock[]::new));
        try {
            // 유지 시간을 정하지 않으면 작업이 끝날 때까지 Redisson이 락을 자동으로 연장한다.
            if (!lock.tryLock(LOCK_WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new RuntimeException("요청이 몰려 처리하지 못했습니다. 잠시 후 다시 시도해주세요.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("예매 중 통신 오류가 발생했습니다.");
        }
        try {
            task.run();
        } finally {
            lock.unlock();
        }
    }

    private static String seatKey(Long seatId) { return "lock:seat:" + seatId; }

    private static String userKey(Long userId) { return "lock:user:" + userId; }
}
