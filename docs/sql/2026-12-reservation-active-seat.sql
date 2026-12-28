-- 기존 DB에 한 번만 실행합니다. (새로 만든 DB는 필요 없음)
-- 좌석당 예매 기록 1건 -> 좌석당 "확정" 예매 1건으로 중복 불가 조건을 바꿉니다.

-- 1. seat_id 외래 키가 쓸 일반 인덱스를 만든 뒤, 기존 중복 불가 조건을 지웁니다.
CREATE INDEX idx_reservations_seat_id ON reservations (seat_id);
ALTER TABLE reservations DROP INDEX UKjl16bfl4dksr486xvvo97e11d;

-- 2. 확정된 예매만 좌석 번호를 갖는 열을 추가하고 채웁니다.
ALTER TABLE reservations ADD COLUMN active_seat_id BIGINT NULL;
UPDATE reservations SET active_seat_id = seat_id WHERE status = 'CONFIRMED';
ALTER TABLE reservations ADD CONSTRAINT uk_reservations_active_seat UNIQUE (active_seat_id);
