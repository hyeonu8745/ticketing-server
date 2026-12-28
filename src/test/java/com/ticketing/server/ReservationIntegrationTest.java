package com.ticketing.server;

import com.ticketing.server.domain.Category;
import com.ticketing.server.domain.Event;
import com.ticketing.server.domain.ReservationStatus;
import com.ticketing.server.domain.Seat;
import com.ticketing.server.domain.SeatStatus;
import com.ticketing.server.domain.User;
import com.ticketing.server.repository.CategoryRepository;
import com.ticketing.server.repository.EventRepository;
import com.ticketing.server.repository.ReservationRepository;
import com.ticketing.server.repository.SeatRepository;
import com.ticketing.server.repository.UserRepository;
import com.ticketing.server.service.QueueService;
import com.ticketing.server.service.ReservationFacade;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.redisson.api.RScoredSortedSet;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 실제 MySQL과 Redis에 연결해 예매·취소·대기열을 확인한다. */
@SpringBootTest
class ReservationIntegrationTest {

    private static final long START_POINT = 10_000L;
    private static final long PRICE = 1_000L;

    @Autowired ReservationFacade facade;
    @Autowired QueueService queueService;
    @Autowired RedissonClient redisson;
    @Autowired UserRepository users;
    @Autowired SeatRepository seats;
    @Autowired EventRepository events;
    @Autowired CategoryRepository categories;
    @Autowired ReservationRepository reservations;

    private Event event;
    private Seat seat;

    @BeforeEach
    void setUp() {
        Category category = categories.findAll().get(0);
        event = events.save(Event.builder().title("테스트 공연").category(category).totalSeats(2).build());
        seat = newSeat("A1");
        redisson.getKeys().delete(waitingKey(), activeKey());
    }

    @Test
    @DisplayName("50명이 같은 좌석을 동시에 예매하면 1명만 성공한다")
    void onlyOneWinsTheSeat() throws Exception {
        List<Runnable> tasks = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            User user = newUser();
            queueService.joinQueue(event.getId(), user.getId());
            tasks.add(() -> facade.reserveSeatWithLock(event.getId(), seat.getId(), user.getId()));
        }

        assertThat(runTogether(tasks)).isEqualTo(1);
        assertThat(seats.findById(seat.getId()).orElseThrow().getStatus()).isEqualTo(SeatStatus.RESERVED);
    }

    @Test
    @DisplayName("한 회원이 두 좌석을 동시에 예매해도 포인트와 예매 수가 맞는다")
    void pointsStayConsistent() throws Exception {
        User user = newUser();
        Seat other = newSeat("A2");
        queueService.joinQueue(event.getId(), user.getId());

        int success = runTogether(List.of(
                () -> facade.reserveSeatWithLock(event.getId(), seat.getId(), user.getId()),
                () -> facade.reserveSeatWithLock(event.getId(), other.getId(), user.getId())));

        assertThat(pointOf(user)).isEqualTo(START_POINT - PRICE * success);
    }

    @Test
    @DisplayName("취소한 좌석을 다른 회원이 다시 예매할 수 있다")
    void cancelledSeatCanBeBookedAgain() {
        User first = newUser();
        User second = newUser();
        facade.cancelWithLock(book(first), first.getId());

        book(second);

        assertThat(pointOf(first)).isEqualTo(START_POINT);
        assertThat(reservations.countByUserIdAndStatus(first.getId(), ReservationStatus.CANCELLED)).isEqualTo(1);
        assertThat(reservations.countByUserIdAndStatus(second.getId(), ReservationStatus.CONFIRMED)).isEqualTo(1);
    }

    @Test
    @DisplayName("같은 예매를 동시에 여러 번 취소해도 환불은 한 번이다")
    void refundsOnlyOnce() throws Exception {
        User user = newUser();
        Long reservationId = book(user);

        List<Runnable> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) tasks.add(() -> facade.cancelWithLock(reservationId, user.getId()));

        assertThat(runTogether(tasks)).isEqualTo(1);
        assertThat(pointOf(user)).isEqualTo(START_POINT);
    }

    @Test
    @DisplayName("다른 회원의 예매는 좌석을 바꿀 수 없다")
    void cannotChangeOthersSeat() {
        User owner = newUser();
        User stranger = newUser();
        Long reservationId = book(owner);
        Seat other = newSeat("A2");

        assertThatThrownBy(() -> facade.changeSeatWithLock(reservationId, other.getId(), stranger.getId()))
                .hasMessageContaining("권한");
        assertThat(seats.findById(other.getId()).orElseThrow().getStatus()).isEqualTo(SeatStatus.AVAILABLE);
    }

    @Test
    @DisplayName("좌석을 바꾸면 원래 좌석을 다른 회원이 예매할 수 있다")
    void changedSeatIsReleased() {
        User owner = newUser();
        Long reservationId = book(owner);
        Seat other = newSeat("A2");

        facade.changeSeatWithLock(reservationId, other.getId(), owner.getId());
        book(newUser());

        assertThat(seats.findById(other.getId()).orElseThrow().getStatus()).isEqualTo(SeatStatus.RESERVED);
    }

    @Test
    @DisplayName("입장 인원은 정원을 넘지 않고, 넘친 사람은 순번을 받는다")
    void activeUsersStayWithinLimit() {
        int extra = 200;
        for (long id = 1; id <= QueueService.ACTIVE_LIMIT + extra; id++) {
            queueService.joinQueue(event.getId(), id);
        }
        queueService.letUsersEnter(event.getId(), 100);

        assertThat(active().size()).isEqualTo(QueueService.ACTIVE_LIMIT);
        assertThat(waiting().size()).isEqualTo(extra);
    }

    @Test
    @DisplayName("입장 시간이 지난 사람은 예매할 수 없고, 빈 자리는 기다리던 사람에게 간다")
    void expiredUsersLeave() {
        long entered = System.currentTimeMillis() - QueueService.ACTIVE_TTL.toMillis() - 1_000;
        for (long id = 1; id <= QueueService.ACTIVE_LIMIT; id++) active().add(entered, id);
        waiting().add(System.currentTimeMillis(), 9_999L);

        assertThat(queueService.isAllowedToReserve(event.getId(), 1L)).isFalse();
        queueService.letUsersEnter(event.getId(), 100);

        assertThat(active().readAll()).containsExactly(9_999L);
        assertThat(waiting().isEmpty()).isTrue();
    }

    @Test
    @DisplayName("기다리는 사람이 있으면 새로 온 사람은 뒤에 선다")
    void newcomerDoesNotSkipTheLine() {
        waiting().add(System.currentTimeMillis() - 1_000, 9_999L);

        assertThat(queueService.joinQueue(event.getId(), 1L).position()).isEqualTo(2L);
    }

    // ── 도우미 ─────────────────────────────────────────

    private User newUser() {
        return users.save(User.builder().email(UUID.randomUUID() + "@test.local").name("테스트")
                .password("not-used").point(START_POINT).build());
    }

    private Seat newSeat(String number) {
        return seats.save(Seat.builder().event(event).seatNumber(number).price(PRICE)
                .status(SeatStatus.AVAILABLE).build());
    }

    private Long book(User user) {
        queueService.joinQueue(event.getId(), user.getId());
        facade.reserveSeatWithLock(event.getId(), seat.getId(), user.getId());
        return reservations.findAllByUserIdAndStatusOrderByReservedAtDesc(user.getId(), ReservationStatus.CONFIRMED)
                .get(0).getId();
    }

    private Long pointOf(User user) {
        return users.findById(user.getId()).orElseThrow().getPoint();
    }

    /** 모든 작업을 같은 순간에 시작시키고, 성공한 수를 돌려준다. */
    private int runTogether(List<Runnable> tasks) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(tasks.size())) {
            List<Future<Boolean>> results = new ArrayList<>();
            for (Runnable task : tasks) {
                results.add(pool.submit(() -> {
                    start.await();
                    try {
                        task.run();
                        return true;
                    } catch (RuntimeException e) {
                        return false;
                    }
                }));
            }
            start.countDown();
            int success = 0;
            for (Future<Boolean> result : results) if (result.get()) success++;
            return success;
        }
    }

    private String waitingKey() { return QueueService.WAITING_QUEUE_KEY + event.getId(); }

    private String activeKey() { return QueueService.ACTIVE_QUEUE_KEY + event.getId(); }

    private RScoredSortedSet<Long> waiting() { return redisson.getScoredSortedSet(waitingKey()); }

    private RScoredSortedSet<Long> active() { return redisson.getScoredSortedSet(activeKey()); }
}
