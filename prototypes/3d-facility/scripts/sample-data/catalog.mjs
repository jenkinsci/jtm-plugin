/**
 * Synthetic test catalogue + failure templates for the large sample run
 * ("shop-platform/nightly-full", ~220 tests in 8 groups). Deterministic.
 */

export const GROUPS = {
  'API Testing': ['OrderApiTest', 'CartApiTest', 'CustomerApiTest', 'InventoryApiTest'],
  'Database Testing': ['CustomerRepositoryTest', 'OrderRepositoryTest', 'SchemaMigrationTest'],
  'UI Testing': ['CheckoutE2ETest', 'SearchE2ETest', 'AccountE2ETest'],
  'Integration Testing': ['InvoiceCalculationTest', 'ShippingIntegrationTest', 'NotificationIntegrationTest'],
  Payment: ['RefundServiceTest', 'PspWebhookTest', 'PaymentRetryTest'],
  Search: ['SearchIndexTest', 'SearchRankingTest', 'AutocompleteTest'],
  Security: ['AuthTokenTest', 'PermissionTest', 'CsrfProtectionTest'],
  Performance: ['ResponseTimeTest', 'BulkImportPerfTest'],
};

const VERBS = ['create', 'update', 'delete', 'findById', 'list', 'search', 'validate', 'calculate', 'export', 'cancel', 'retry', 'merge'];
const OUTCOMES = [
  'returns200', 'returns404WhenMissing', 'rejectsInvalidInput', 'persistsChanges', 'emitsEvent', 'isIdempotent',
  'handlesEmptyResult', 'respectsPagination', 'returnsSortedResult', 'keepsAuditTrail',
];

const PKG = {
  'API Testing': 'com.example.shop.api',
  'Database Testing': 'com.example.shop.persistence',
  'UI Testing': 'e2e/specs',
  'Integration Testing': 'com.example.shop.integration',
  Payment: 'com.example.shop.payment',
  Search: 'com.example.shop.search',
  Security: 'com.example.shop.security',
  Performance: 'com.example.shop.perf',
};

export function lcg(seed) {
  let s = seed >>> 0;
  return () => ((s = (Math.imul(s, 1664525) + 1013904223) >>> 0) / 2 ** 32);
}

/** Builds the catalogue: [{ testCaseId, name, group, cls, method, kind }] */
export function buildCatalog() {
  const rnd = lcg(7);
  const tests = [];
  let id = 1000;
  for (const [group, classes] of Object.entries(GROUPS)) {
    for (const cls of classes) {
      const count = 6 + Math.floor(rnd() * 9);
      const used = new Set();
      while (used.size < count) {
        const m = `${VERBS[Math.floor(rnd() * VERBS.length)]}_${OUTCOMES[Math.floor(rnd() * OUTCOMES.length)]}`;
        if (used.has(m)) continue;
        used.add(m);
        tests.push({ testCaseId: `TC-${id++}`, name: `${cls}.${m}`, group, cls, method: m, baseMs: 20 + Math.floor(rnd() * (group === 'UI Testing' ? 9000 : group === 'Performance' ? 20000 : 900)) });
      }
    }
  }
  return tests;
}

/** Realistic failure details for a test, by kind. */
export function failureFor(t, kind, rnd) {
  const pkg = PKG[t.group];
  const line = 30 + Math.floor(rnd() * 180);
  const frame = t.group === 'UI Testing' ? `    at ${pkg}/${t.cls.replace('E2ETest', '').toLowerCase()}.spec.ts:${line}:18` : `\tat ${pkg}.${t.cls}.${t.method}(${t.cls}.java:${line})`;
  const junit = '\tat java.base/java.lang.reflect.Method.invoke(Method.java:580)\n\tat org.junit.platform.commons.util.ReflectionUtils.invokeMethod(ReflectionUtils.java:728)';
  switch (kind) {
    case 'assert': {
      const exp = 10 + Math.floor(rnd() * 90);
      const act = exp + 1 + Math.floor(rnd() * 3);
      return {
        summary: `Result count differs: ${act} items instead of ${exp} – the query no longer filters archived entries.`,
        expected: String(exp), actual: String(act),
        errorMessage: `expected: <${exp}> but was: <${act}>`,
        stackTrace: `org.opentest4j.AssertionFailedError: expected: <${exp}> but was: <${act}>\n\tat org.junit.jupiter.api.AssertEquals.failNotEqual(AssertEquals.java:197)\n${frame}\n${junit}`,
        log: `DEBUG query: SELECT … WHERE tenant_id=? (archived filter: <none>)\nDEBUG rows=${act}`,
      };
    }
    case 'http500': {
      return {
        summary: 'Endpoint answered 500 Internal Server Error – a mapper threw on a null field in the response DTO.',
        expected: 'HTTP 200 OK', actual: 'HTTP 500 Internal Server Error\n{ "error": "Internal Server Error", "path": "/api/v1/…" }',
        errorMessage: '1 expectation failed.\nExpected status code <200> but was <500>.',
        stackTrace: `java.lang.AssertionError: 1 expectation failed.\nExpected status code <200> but was <500>.\n\tat io.restassured.internal.ValidatableResponseOptionsImpl.statusCode(ValidatableResponseOptionsImpl.java:89)\n${frame}\n${junit}`,
        log: 'ERROR [exec-3] o.a.c.c.C.[dispatcherServlet] : Servlet.service() threw exception\njava.lang.NullPointerException: Cannot invoke "String.trim()" because "dto.reference" is null',
      };
    }
    case 'timeout': {
      return {
        summary: 'Expected event did not arrive within 10 s – the consumer group is lagging behind.',
        expected: 'event OrderUpdated received within 10 s', actual: 'no event after 10 s (consumer lag 1,842)',
        errorMessage: `org.awaitility.core.ConditionTimeoutException: Condition with lambda expression in ${t.cls} was not fulfilled within 10 seconds.`,
        stackTrace: `org.awaitility.core.ConditionTimeoutException: Condition with lambda expression in ${t.cls} was not fulfilled within 10 seconds.\n\tat org.awaitility.core.ConditionAwaiter.await(ConditionAwaiter.java:167)\n${frame}\n${junit}`,
        log: 'WARN  kafka consumer group shop-events lag=1842 partition=3\nDEBUG polling… 0 records',
      };
    }
    case 'npe': {
      return {
        summary: 'NullPointerException in production code: optional customer address is dereferenced without a check.',
        errorMessage: 'java.lang.NullPointerException: Cannot invoke "Address.getCountry()" because "customer.address" is null',
        stackTrace: `java.lang.NullPointerException: Cannot invoke "Address.getCountry()" because "customer.address" is null\n\tat com.example.shop.tax.TaxResolver.resolve(TaxResolver.java:58)\n\tat com.example.shop.order.OrderService.price(OrderService.java:131)\n${frame}\n${junit}`,
      };
    }
    case 'constraint': {
      return {
        summary: 'Duplicate key on insert – test data from a previous test is not cleaned up.',
        expected: 'row inserted', actual: 'duplicate key value violates unique constraint "uk_customer_email"',
        errorMessage: 'org.springframework.dao.DataIntegrityViolationException: could not execute statement; constraint [uk_customer_email]',
        stackTrace: `org.springframework.dao.DataIntegrityViolationException: could not execute statement; SQL [n/a]; constraint [uk_customer_email]\nCaused by: org.postgresql.util.PSQLException: ERROR: duplicate key value violates unique constraint "uk_customer_email"\n  Detail: Key (email)=(erika@example.com) already exists.\n${frame}\n${junit}`,
        log: 'DEBUG insert into customer (email, …) values (?, …)\nERROR SQL Error: 0, SQLState: 23505',
      };
    }
    case 'locator': {
      return {
        summary: 'UI element not found – the "Apply filter" button was renamed in the last frontend release.',
        expected: "getByRole('button', { name: 'Apply filter' }) visible", actual: 'no element matches (closest: "Apply filters")',
        errorMessage: "TimeoutError: locator.click: Timeout 15000ms exceeded.\nwaiting for getByRole('button', { name: 'Apply filter' })",
        stackTrace: `TimeoutError: locator.click: Timeout 15000ms exceeded.\nCall log:\n  - waiting for getByRole('button', { name: 'Apply filter' })\n\n${frame}`,
      };
    }
    case 'perf': {
      const p95 = 380 + Math.floor(rnd() * 300);
      return {
        summary: `p95 latency ${p95} ms exceeds the 300 ms budget (N+1 queries after the last ORM upgrade).`,
        expected: 'p95 < 300 ms', actual: `p95 = ${p95} ms (p50 = ${Math.floor(p95 / 2.6)} ms)`,
        errorMessage: `expected p95 < 300 ms but was ${p95} ms`,
        stackTrace: `org.opentest4j.AssertionFailedError: expected p95 < 300 ms but was ${p95} ms\n${frame}\n${junit}`,
        log: `INFO  warmup 200 requests\nINFO  measured 2000 requests: p50=${Math.floor(p95 / 2.6)}ms p95=${p95}ms p99=${p95 * 2}ms`,
      };
    }
    default:
      throw new Error(`unknown failure kind ${kind}`);
  }
}

/** Failure kind that fits a group. */
export function kindFor(group, rnd) {
  const byGroup = {
    'API Testing': ['http500', 'assert'],
    'Database Testing': ['constraint', 'assert'],
    'UI Testing': ['locator'],
    'Integration Testing': ['timeout', 'assert'],
    Payment: ['timeout', 'http500', 'npe'],
    Search: ['assert', 'timeout'],
    Security: ['assert', 'http500'],
    Performance: ['perf'],
  }[group];
  return byGroup[Math.floor(rnd() * byGroup.length)];
}
