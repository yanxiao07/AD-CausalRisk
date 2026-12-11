import { getAssessment, getAssessmentReviews, getAssessmentTaskInput } from '@/api/assessments.js'

const HISTORY_LIMIT = 20

function reuseRequest(requests, key, load) {
  if (!requests.has(key)) {
    const pending = load(key)
    requests.set(key, pending)
    pending.catch(() => requests.delete(key))
  }
  return requests.get(key)
}

// A drawer load owns these requests. Closing, switching or refreshing the archive replaces it.
export function createArchiveHistory(assessments) {
  const latest = assessments.slice(0, HISTORY_LIMIT)
  const detailRequests = new Map()
  const windowRequests = new Map()
  const reviewRequests = new Map()

  const detail = id => reuseRequest(detailRequests, id, getAssessment)
  const predictionWindow = taskId => taskId
    ? reuseRequest(windowRequests, taskId, id => getAssessmentTaskInput(id)
        .then(input => input?.request?.predictionWindowMonths ?? null))
    : Promise.resolve(null)

  async function windows() {
    const entries = await Promise.all(latest.map(async item => [
      item.taskId, await predictionWindow(item.taskId).catch(() => null)
    ]))
    return Object.fromEntries(entries)
  }

  async function reviews() {
    const results = await Promise.allSettled(latest.map(({ assessmentId }) =>
      reuseRequest(reviewRequests, assessmentId, async id => {
        const records = await getAssessmentReviews(id)
        if (!Array.isArray(records)) throw new Error('Invalid review history')
        return records.filter(review => review?.reviewedAt)
          .map(review => ({ ...review, assessmentId: review.assessmentId ?? id }))
      })))
    return {
      items: results.flatMap(result => result.status === 'fulfilled' ? result.value : []),
      failedCount: results.filter(result => result.status === 'rejected').length
    }
  }

  return { detail, predictionWindow, windows, reviews }
}
