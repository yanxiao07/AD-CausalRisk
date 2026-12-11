import assert from 'node:assert/strict'
import { test } from 'node:test'
import { formatDate, formatDateTime, formatShortDateTime, parseInstant } from '../src/utils/datetime.js'

test('explicit offsets and naive Java timestamps resolve to the same business time', () => {
  for (const value of [
    '2026-12-11T00:30:00Z',
    '2026-12-11T00:30:00',
    '2026-12-11T08:30:00+08:00',
    '2026-12-10T16:30:00-08:00'
  ]) {
    assert.equal(parseInstant(value).toISOString(), '2026-12-11T00:30:00.000Z')
    assert.equal(formatDateTime(value), '2026/12/11 08:30')
    assert.equal(formatShortDateTime(value), '12/11 08:30')
  }
  assert.equal(parseInstant('2026-12-11T00:30:00.123456789').toISOString(), '2026-12-11T00:30:00.123Z')
})

test('date-only values, business midnight, missing dates and explicit formatting options', () => {
  assert.equal(formatDate('2026-12-11'), '2026/12/11')
  assert.equal(formatDate('2026-12-11T16:05:00Z'), '2026/12/12')
  assert.equal(formatDateTime('2026-12-11T16:05:00Z'), '2026/12/12 00:05')
  assert.equal(formatShortDateTime('2026-12-11T16:05:00Z'), '12/12 00:05')
  assert.equal(formatDateTime('2026-12-11T00:30:00Z', { timeZone: 'UTC' }), '2026/12/11 00:30')
  for (const value of [null, undefined, '', '  ', 'invalid-date']) {
    assert.equal(parseInstant(value), null)
    assert.equal(formatDateTime(value), '—')
    assert.equal(formatShortDateTime(value), '—')
    assert.equal(formatDate(value), '—')
  }
})
