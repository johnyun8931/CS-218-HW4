import http from "k6/http";
import { check, sleep } from "k6";

export const options = {
  vus: 20,
  duration: "30s",
};

const BASE_URL = __ENV.BASE_URL || "http://localhost:8080";

export default function () {
  const idempotencyKey = `k6-${__VU}-${__ITER}`;
  const payload = JSON.stringify({
    customer_id: "cust-load",
    item_id: "item-load",
    quantity: 1,
  });

  const res = http.post(`${BASE_URL}/orders`, payload, {
    headers: {
      "Content-Type": "application/json",
      "Idempotency-Key": idempotencyKey,
    },
  });

  check(res, {
    "status is 201": (r) => r.status === 201,
  });

  sleep(1);
}
