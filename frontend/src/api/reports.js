import request from './request.js'
import { attachmentError, readAttachment, saveBlob } from '@/utils/attachments.js'

/**
 * GET /api/reports/{assessmentId}
 * 契约里的响应体就是 Assessment（与 GET /api/assessments/{id} 同构），
 * 权限也复用同一套 canReadRawScores 判定。
 */
export function getReport(assessmentId) {
  return request.get(`/reports/${assessmentId}`)
}

/**
 * GET /api/reports/{assessmentId}/download?format=pdf|html|json&audience=research|doctor
 *
 * 返回真实文件（PDF 由后端 PDFBox + ReportSans.ttf 生成），响应头带
 * Content-Disposition: attachment。这里用 fetch 拿二进制，避免 request.js 的
 * Envelope 解析把 PDF 当 JSON。
 */
export async function downloadReport(assessmentId, { format = 'pdf', audience = 'research' } = {}) {
  const response = await fetch(
    `/api/reports/${assessmentId}/download?format=${encodeURIComponent(format)}&audience=${encodeURIComponent(audience)}`,
    { credentials: 'include' }
  )

  if (!response.ok) {
    const fallback =
      response.status === 401
        ? '登录已过期，请重新登录后再导出'
        : response.status === 403
          ? '当前账号无权导出该报告'
          : '报告导出失败，请稍后重试'
    const error = await attachmentError(response, fallback)
    error.code = response.status
    throw error
  }

  const { blob, filename } = await readAttachment(response, `assessment-${assessmentId}.${format}`)
  return saveBlob(blob, filename)
}
