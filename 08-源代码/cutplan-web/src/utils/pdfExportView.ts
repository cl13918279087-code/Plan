/**
 * PDF 导出（4.21.3）的提示文案分派（S-24c）。
 *
 * <p>为什么单独一层：同一句「导出失败」对应三种完全不同的用户动作——
 * 计划没了要刷新、任务全没排期要去排期、服务异常要重试。错误码到人话的
 * 映射放组件里就没法单测，放到这里每条分支都有断言。
 */

/** 导出成功提示：带服务端文件名与体积。 */
export function pdfExportSavedText(fileName: string, bytes: number): string {
  const kb = Math.max(1, Math.round(bytes / 1024))
  return `已导出 ${fileName}（${kb} KB）`
}

/**
 * 导出失败提示。`message` 是后端原文（E10001 会点名「计划没有已排期的任务」）。
 *
 * <p>E10005 是全局兜底码：中文字体缺失时后端 500 也只回这个码与通用文案
 * （字体路径只在服务端日志里），所以这里补一句排查方向，否则用户只会反复重试。
 */
export function describePdfExportError(code: string, message?: string): string {
  const text = (message ?? '').trim()
  switch (code) {
    case 'E20002':
      return '导出失败：计划不存在或已被删除，请刷新页面后重试'
    case 'E10001':
      return text ? `导出失败：${text}` : '导出失败：当前计划没有已排期的任务，无法导出 PDF'
    case 'E10005':
      return '导出失败：服务暂不可用或网络异常，请稍后重试；若反复失败请联系管理员检查 PDF 中文字体配置'
    default:
      return text ? `导出失败（${code}）：${text}` : `导出失败（${code}）`
  }
}
