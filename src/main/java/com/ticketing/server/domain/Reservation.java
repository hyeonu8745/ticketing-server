package com.ticketing.server.domain;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import java.time.LocalDateTime;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "reservations")
public class Reservation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id")
    private User user;

    // 취소 기록을 남기므로 한 좌석에 예매 기록이 여러 건 있을 수 있다.
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "seat_id")
    private Seat seat;

    /**
     * 확정된 예매만 좌석 번호를 갖고, 취소하면 null이 된다.
     * 중복 불가 조건은 null을 검사하지 않으므로 "한 좌석에 확정 예매는 1건"을 DB가 보장한다.
     */
    @Column(name = "active_seat_id", unique = true)
    private Long activeSeatId;

    private LocalDateTime reservedAt;

    // 🌟 1. 예약 상태 추가 (기본값: CONFIRMED)
    @Enumerated(EnumType.STRING)
    private ReservationStatus status = ReservationStatus.CONFIRMED;

    @Builder
    public Reservation(User user, Seat seat, LocalDateTime reservedAt, ReservationStatus status) {
        this.user = user;
        this.seat = seat;
        this.reservedAt = reservedAt;
        // 🌟 2. 상태값이 넘어오면 설정, 없으면 기본값 유지
        this.status = (status != null) ? status : ReservationStatus.CONFIRMED;
        this.activeSeatId = (this.status == ReservationStatus.CONFIRMED && seat != null) ? seat.getId() : null;
    }

    // 🌟 3. 소프트 딜리트를 위한 상태 변경 메서드
    public void cancel() {
        if (this.status == ReservationStatus.CANCELLED) {
            throw new IllegalStateException("이미 취소된 예매입니다.");
        }
        this.status = ReservationStatus.CANCELLED;
        this.activeSeatId = null;
    }

    public void updateSeat(Seat newSeat) {
        this.seat = newSeat;
        this.activeSeatId = newSeat.getId();
    }
}