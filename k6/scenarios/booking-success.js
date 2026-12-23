import { check } from 'k6';
import { Trend } from 'k6/metrics';
import { recordBookingOutcome } from '../lib/api.js';
import { bookingPayload, postBooking, userIdForIteration } from '../lib/booking.js';

// 구간마다 재고를 요청 수보다 크게 초기화한다. 매진 응답도 실패로 판정한다.
const targetTps = 50;
const duration = '15s';
const preAllocatedVUs = 100;
const maxVUs = 1000;

const confirmedDuration = new Trend('booking_confirmed_duration', true);

export const options = {
    scenarios: {
        booking_success: {
            executor: 'constant-arrival-rate',
            rate: targetTps,
            timeUnit: '1s',
            duration,
            preAllocatedVUs,
            maxVUs,
        },
    },
    thresholds: {
        checks: ['rate==1'],
        booking_success_total: ['count>0'],
        booking_unexpected_response_rate: ['rate==0'],
        dropped_iterations: ['count==0'],
        booking_confirmed_duration: ['p(95)<5000', 'p(99)<10000'],
    },
    summaryTrendStats: ['min', 'avg', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

const payload = bookingPayload();

export default function () {
    const res = postBooking(userIdForIteration(), payload);
    const outcome = recordBookingOutcome(res);
    if (outcome === 'CONFIRMED') confirmedDuration.add(res.timings.duration);

    check(res, {
        'booking is confirmed': () => outcome === 'CONFIRMED',
    });
}
