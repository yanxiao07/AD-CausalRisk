import request from './request'

export function listPatientIndex() {
  return request.get('/admin/patients')
}

export function listPatientIndexSubjects() {
  return request.get('/admin/patients/subjects')
}

export function listPatientMergeOperations() {
  return request.get('/admin/patients/operations')
}

export function mergePatientArchives({ subjectIds, displayName, reason }) {
  return request.post('/admin/patients/merge', { subjectIds, displayName, reason })
}

export function rollbackPatientMerge(patientId, reason) {
  return request.post(`/admin/patients/${patientId}/rollback`, { reason })
}
