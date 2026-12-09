import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { modelExplanationReference } from '../src/utils/researchResults.js'

function receipt(kind) {
  const path = new URL(`../../docs/contracts/examples/research-table-agent/response-${kind}.json`, import.meta.url)
  return JSON.parse(readFileSync(path, 'utf8'))
}

for (const kind of ['seven', 'ten']) {
  test(`reads the saved reference for ${kind} features`, () => {
    const result = receipt(kind)
    const [ad, other] = result.explanation.referenceCif[0]
    assert.deepEqual(modelExplanationReference(result), {
      label: '模型保存的特征中位数', sha256: result.binding.referenceSha256, months: 24, ad, other
    })
    assert.notEqual(ad, result.prediction.adCif24m)
  })
}

test('distinguishes a saved mean and preserves a legitimate zero', () => {
  const result = receipt('seven')
  result.binding.referencePolicy = 'SAVED_TABLE_MEAN'
  result.explanation.referenceCif = [[0, 0.25]]
  const reference = modelExplanationReference(result)
  assert.equal(reference.label, '模型保存的特征均值')
  assert.equal(reference.ad, 0)
})

test('leaves the reference unavailable for incomplete or incompatible receipts', () => {
  const cases = [
    result => delete result.explanation.referenceCif,
    result => delete result.binding,
    result => { result.binding.referenceSha256 = 'unknown' },
    result => { result.binding.referencePolicy = 'UNKNOWN' },
    result => result.binding.causeOrder.reverse(),
    result => { result.binding.predictionWindowMonths = 12 },
    result => { result.explanation.referenceCif = [['0.2', 0.3]] },
    result => { result.explanation.referenceCif = [[0.8, 0.5]] },
    result => { result.explanation.referenceCif.push([0.2, 0.3]) }
  ]
  for (const change of cases) {
    const result = receipt('seven')
    change(result)
    assert.equal(modelExplanationReference(result), null)
  }
  assert.equal(modelExplanationReference(receipt('blocked')), null)
})
