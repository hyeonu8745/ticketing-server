# DEAR TICKET 백엔드

> 같은 좌석이 두 번 팔리지 않도록 대기열과 분산 락을 적용한 티켓팅 시스템의 서버입니다.

![CI](https://github.com/hyeonu8745/ticketing-server/actions/workflows/ci.yml/badge.svg)

**포트폴리오 PDF:** [DEAR TICKET 포트폴리오 보기](https://drive.google.com/file/d/1ypziRylpATF8RrXUZd8YDHWnvrTNFYrq/view?usp=sharing) (구성·장애 실험·부하 테스트·문제 해결, 17장)

- 전체 소개, 화면, 부하 테스트 결과: [dear-ticket](https://github.com/hyeonu8745/dear-ticket)
- 다른 저장소: [ticketing-frontend](https://github.com/hyeonu8745/ticketing-frontend) · [ticketing-ai](https://github.com/hyeonu8745/ticketing-ai)

## 사용 기술

| 구분 | 사용 |
|---|---|
| 서버 | Java 21, Spring Boot 4, Spring Security, Spring Data JPA |
| 데이터 | MySQL 8, Redis 7, Redisson |
| 인증 | JWT (1시간), 회원·관리자 권한 구분 |
| 모니터링 | Spring Boot Actuator, Prometheus, Grafana |
| 실행·검사 | Docker Compose, GitHub Actions |

## 예매 처리

![예매 처리 순서](https://raw.githubusercontent.com/hyeonu8745/dear-ticket/main/docs/images/reservation_flow.png)

| 단계 | 하는 일 | 코드 |
|---|---|---|
| 대기열 | 공연마다 500명까지 입장, 나머지는 1초마다 빈 자리만큼(최대 100명) 순서대로 입장. 입장 후 5분이 지나면 자리를 비움 | `QueueService`, `QueueScheduler` |
| 락 | 회원과 좌석에 Redisson 분산 락을 걸고, 저장이 끝난 뒤 해제 | `ReservationFacade` |
| 저장 | 좌석 확인, 포인트 차감, 예매·결제 기록을 한 트랜잭션으로 처리 | `ReservationService` |
| 마지막 방어 | 한 좌석에 확정 예매가 2건 저장되지 않도록 DB에서도 차단 | `Reservation.activeSeatId` |

- **락을 트랜잭션 바깥에 둔 이유:** 저장이 끝나기 전에 락이 풀리면 다음 요청이 아직 빈 좌석으로 읽을 수 있습니다.
- **회원에게도 락을 거는 이유:** 같은 회원의 예매와 취소가 겹치면 포인트가 잘못 계산되거나 두 번 환불될 수 있습니다.
- **취소 기록과 재예매:** 취소해도 기록은 남기고 `active_seat_id`만 비웁니다. 그래서 취소된 좌석을 다른 사람이 다시 예매할 수 있습니다.

## 테스트

실제 MySQL과 Redis에 연결해 확인하며, push할 때마다 GitHub Actions에서 실행합니다.

| 확인하는 것 | 결과 |
|---|---|
| 50명이 같은 좌석을 동시에 예매 | 1명만 성공 |
| 한 회원이 두 좌석을 동시에 예매 | 포인트와 예매 수가 일치 |
| 같은 예매를 동시에 10번 취소 | 환불은 한 번 |
| 취소하거나 바꾼 좌석을 다른 회원이 예매 | 성공 |
| 다른 회원의 예매 좌석 변경 | 거절 |
| 700명이 한꺼번에 대기열 진입 | 500명 입장, 200명 대기 |
| 입장 후 5분 경과 | 예매 거절, 다음 사람 입장 |
| 대기자가 있을 때 새로 온 사람 | 맨 뒤에 섬 |

## 주요 API

| 구분 | 주소 |
|---|---|
| 회원 | `POST /api/users/signup` · `POST /api/users/login` · `GET /api/users/me` · `POST /api/users/charge` |
| 공연 | `GET /api/events` · `GET /api/events/{id}` · `GET /api/events/{id}/seats` |
| 대기열 | `GET /api/queue/status` |
| 예매 | `GET·POST /api/reservations` · `DELETE /api/reservations/{id}` · `PUT /api/reservations/{id}/seats/{newSeatId}` |
| 후기 | `GET·POST /api/reviews/events/{eventId}` · `PUT·DELETE /api/reviews/{id}` |
| AI 연동 | `GET /api/events/{id}/recommendations` · `GET /api/events/{id}/forecast` · `POST /api/chat` |
| 관리자 | `/api/admin/**` (공연·예매·회원·후기 관리, 대시보드) |

전체 목록은 서버를 켠 뒤 `http://localhost:8080/swagger-ui/index.html`에서 볼 수 있습니다.

## 실행 방법 (Windows cmd)

준비물: JDK 21, Docker Desktop

```
copy .env.example .env
```

`.env`에 값을 채웁니다: `DB_PASSWORD`, `JWT_SECRET`, `ADMIN_PASSWORD`, `GRAFANA_PASSWORD`, `KOPIS_API_KEY`(공연 정보를 받을 때만)

```
docker compose up -d
gradlew.bat bootRun
```

- NVIDIA GPU가 없으면 첫 줄을 `docker compose up -d ticketing-mysql ticketing-redis prometheus grafana`로 바꿉니다(챗봇 제외).
- 테이블은 처음 켤 때 자동으로 만들어집니다. 2026년 12월 이전에 만든 DB는 `docs/sql`의 SQL을 먼저 한 번 실행합니다.
- 두 대로 실행할 때는 `gradlew.bat build -x test`로 만든 jar를 `--server.port=8080`, `--server.port=8081`로 각각 켭니다.

테스트(MySQL과 Redis가 켜져 있어야 합니다. `.env`의 DB에 테스트 데이터가 저장되니 빈 DB에서 실행하세요):

```
gradlew.bat test
```

## 폴더 구조

```
src/main/java/com/ticketing/server/
├─ controller/   REST API
├─ service/      예매·대기열·공연·후기·관리자·AI 연동
├─ scheduler/    대기열 입장 처리 (1초마다)
├─ domain/       JPA 엔티티
├─ repository/   DB 조회
├─ security/     JWT 발급과 검사
├─ config/       보안, Redis, 관리자 계정 생성
└─ dto/ exception/
docs/sql/        기존 DB 변경 SQL
```

## 알려진 한계

- Spring Boot만 두 대이고 MySQL과 Redis는 한 대입니다.
- 봇 점검은 학습되지 않은 모델에 연결한 실험 기능입니다.
- 포인트 충전에는 락이 없어, 충전과 예매가 같은 순간에 겹치면 금액이 어긋날 수 있습니다.

## 만든 방식

코드는 대부분 AI가 작성했습니다. 저는 만들 기능과 방향을 정하고, 직접 실행하고 부하 테스트를 하며 문제를 찾아 고치게 하고, 배포를 맡았습니다.
