import request from './request.js'

export function getValidationCandidateOptions() {
  return request.get('/doctor/validation-candidates/options')
}

export function createValidationCandidate(payload) {
  return request.post('/doctor/validation-candidates', payload)
}
