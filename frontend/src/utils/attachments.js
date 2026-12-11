function attachmentFilename(disposition, fallback) {
  const parameters = new Map()
  const pattern = /;\s*([^=;\s]+)\s*=\s*(?:"((?:\\.|[^"\\])*)"|([^;]*))/g
  for (const [, name, quoted, bare] of disposition.matchAll(pattern)) {
    parameters.set(name.toLowerCase(), quoted === undefined ? bare.trim() : quoted.replace(/\\(.)/g, '$1'))
  }

  const extended = /^utf-8'[^']*'(.+)$/i.exec(parameters.get('filename*') || '')
  if (extended) {
    try {
      return decodeURIComponent(extended[1])
    } catch {
      // A malformed extended value can still have a usable plain filename.
    }
  }
  return parameters.get('filename') || fallback
}

export async function readAttachment(response, fallback) {
  return {
    blob: await response.blob(),
    filename: attachmentFilename(response.headers.get('Content-Disposition') || '', fallback)
  }
}

export async function attachmentError(response, fallback) {
  const body = await response.json().catch(() => null)
  return new Error(body?.message || fallback)
}

export function saveBlob(blob, filename) {
  const link = document.createElement('a')
  const url = URL.createObjectURL(blob)
  try {
    link.href = url
    link.download = filename
    document.body.appendChild(link)
    link.click()
  } finally {
    link.remove()
    // Immediate release can cancel downloads in some browsers.
    window.setTimeout(() => URL.revokeObjectURL(url), 1000)
  }
  return filename
}
