// k6 load test for POST /transfers. Run it with:
//   docker compose up --build -d
//   docker compose --profile load-test run --rm k6
//
// Two scenarios run one after the other, with the same number of virtual users (VUs):
//   spread       each transfer goes between two random accounts out of 50.
//                Two transfers rarely touch the same account, so they rarely wait for each other.
//   hot_account  every transfer is sent FROM the same account.
//                Every transfer needs the lock on that one account row, so they run one at a time.
// Comparing the two shows the price of locking: same load, very different throughput.
import http from 'k6/http';
import { check } from 'k6';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const ACCOUNT_COUNT = 50;
const STARTING_BALANCE = 1000000;
const JSON_HEADERS = { 'Content-Type': 'application/json' };

export const options = {
  scenarios: {
    spread: { executor: 'constant-vus', exec: 'spreadTransfer', vus: 20, duration: '30s' },
    hot_account: { executor: 'constant-vus', exec: 'hotAccountTransfer', vus: 20, duration: '30s', startTime: '35s' },
  },
  // Pass/fail rules. With a threshold per scenario, k6 also prints each scenario's numbers separately.
  thresholds: {
    'http_req_duration{scenario:spread}': ['p(95)<1000'],
    'http_req_duration{scenario:hot_account}': ['p(95)<3000'],
    'http_req_failed{scenario:spread}': ['rate==0'],
    'http_req_failed{scenario:hot_account}': ['rate==0'],
    checks: ['rate==1'],
  },
};

// Runs once before the scenarios: opens the accounts and gives each one money.
export function setup() {
  const accountIds = [];
  for (let i = 0; i < ACCOUNT_COUNT; i++) {
    const account = http.post(`${BASE_URL}/accounts`, JSON.stringify({ ownerName: `load-test-${i}` }),
      { headers: JSON_HEADERS });
    const accountId = account.json('id');
    http.post(`${BASE_URL}/accounts/${accountId}/deposits`, JSON.stringify({ amount: STARTING_BALANCE }),
      { headers: { ...JSON_HEADERS, 'Idempotency-Key': crypto.randomUUID() } });
    accountIds.push(accountId);
  }
  return { accountIds };
}

export function spreadTransfer(data) {
  const from = randomAccount(data.accountIds);
  let to = randomAccount(data.accountIds);
  while (to === from) {
    to = randomAccount(data.accountIds);
  }
  sendTransfer(from, to);
}

export function hotAccountTransfer(data) {
  const hotAccount = data.accountIds[0];
  const to = randomAccount(data.accountIds.slice(1));
  sendTransfer(hotAccount, to);
}

// Runs once after the scenarios. Money only moved between our accounts, so their total
// must still be exactly what we deposited, and no account may be below zero.
export function teardown(data) {
  let total = 0;
  let negativeAccounts = 0;
  for (const accountId of data.accountIds) {
    const balance = Number(http.get(`${BASE_URL}/accounts/${accountId}`).json('balance'));
    total += balance;
    if (balance < 0) {
      negativeAccounts++;
    }
  }
  console.log(`Total balance after the test: ${total.toFixed(2)}, accounts below zero: ${negativeAccounts}`);
  check(total, { 'no money was created or lost': (t) => t.toFixed(2) === (ACCOUNT_COUNT * STARTING_BALANCE).toFixed(2) });
  check(negativeAccounts, { 'no account went below zero': (n) => n === 0 });
}

function sendTransfer(from, to) {
  const response = http.post(`${BASE_URL}/transfers`,
    JSON.stringify({ fromAccountId: from, toAccountId: to, amount: 1.00 }),
    { headers: { ...JSON_HEADERS, 'Idempotency-Key': crypto.randomUUID() } });
  check(response, { 'transfer created (201)': (r) => r.status === 201 });
}

function randomAccount(accountIds) {
  return accountIds[Math.floor(Math.random() * accountIds.length)];
}
