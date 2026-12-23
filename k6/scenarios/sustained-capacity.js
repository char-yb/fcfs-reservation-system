import { check } from 'k6';
import { parseJson, recordBookingOutcome } from '../lib/api.js';
import { bookingPayload, getCheckout, postBooking, userIdForIteration } from '../lib/booking.js';
import { config } from '../lib/config.js';

// 예약과 조회를 따로 측정한다. 구간마다 --capacity로 데이터를 초기화한다.
const endpoint = 'booking';
const targetRate = 30;
const duration = '5m';

if (!['booking', 'checkout'].includes(endpoint)) throw new Error('지원하지 않는 경로입니다.');

export const options = {
    scenarios: {
        capacity: {
            executor: 'constant-arrival-rate',
            rate: targetRate,
            timeUnit: '1s',
            duration,
            preAllocatedVUs: 200,
            maxVUs: 1000,
        },
    },
    thresholds: {
        checks: ['rate>=0.999'],
        http_req_duration: ['p(99)<=1000'],
        dropped_iterations: ['count==0'],
    },
    summaryTrendStats: ['avg', 'p(95)', 'p(99)', 'max'],
};

const payload = bookingPayload();

export default function () {
    const userId = userIdForIteration();
    if (endpoint === 'booking') {
        const outcome = recordBookingOutcome(postBooking(userId, payload));
        check(outcome, { 'booking is confirmed': value => value === 'CONFIRMED' });
        return;
    }

    const res = getCheckout(userId);
    const body = parseJson(res);
    check(res, {
        'checkout matches user and option': () =>
            res.status === 200 &&
            body?.success === true &&
            body.data?.user?.id === userId &&
            body.data?.product?.productOptionId === config.productOptionId,
    });
}
