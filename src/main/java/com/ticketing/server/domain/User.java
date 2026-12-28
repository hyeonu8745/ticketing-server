package com.ticketing.server.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "users")
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String email;

    @Column(nullable = false)
    private String name;

    // 암호화된 값이라도 API 응답에 내보내지 않는다.
    @JsonIgnore
    @Column(nullable = false)
    private String password;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private UserRole role;

    // --- 추가된 부분 ---
    @Column(nullable = false)
    private Long point = 0L; // 기본값 0원

    // 포인트 충전 메서드
    public void chargePoint(Long amount) {
        if (amount <= 0) {
            throw new IllegalArgumentException("충전 금액은 0원보다 커야 합니다.");
        }
        this.point += amount;
    }

    // 포인트 차감 메서드
    public void usePoint(Long amount) {
        if (this.point < amount) {
            throw new RuntimeException("잔액이 부족합니다. 현재 잔액: " + this.point);
        }
        this.point -= amount;
    }
    // ------------------

    @Builder
    public User(String email, String name, String password, UserRole role, Long point) {
        this.email = email;
        this.name = name;
        this.password = password;
        this.role = role != null ? role : UserRole.ROLE_USER;
        this.point = point != null ? point : 0L; // 초기 포인트 설정 가능
    }

    public void updateName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("이름은 비어있을 수 없습니다.");
        }
        this.name = name;
    }

    // 비밀번호 변경 (암호화된 값만 전달)
    public void changePassword(String encodedPassword) {
        if (encodedPassword == null || encodedPassword.isBlank()) {
            throw new IllegalArgumentException("비밀번호는 비어있을 수 없습니다.");
        }
        this.password = encodedPassword;
    }

    // 🌟 관리자: 권한 변경
    public void changeRole(UserRole newRole) {
        if (newRole == null) {
            throw new IllegalArgumentException("권한값이 비어있습니다.");
        }
        this.role = newRole;
    }
}