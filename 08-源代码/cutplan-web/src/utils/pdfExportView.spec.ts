import { describe, expect, it } from 'vitest'
import { describePdfExportError, pdfExportSavedText } from '@/utils/pdfExportView'

/**
 * PDF 导出提示分派（S-24c）。
 *
 * <p>三个错误码对应三种用户动作，混成一句「导出失败」用户就不知道是刷新、
 * 去排期还是找管理员——所以每条分支都要钉住。
 */

describe('describePdfExportError', () => {
  it('E20002 让用户刷新（计划没了）', () => {
    const text = describePdfExportError('E20002', '计划不存在')
    expect(text).toContain('已被删除')
    expect(text).toContain('刷新')
  })

  it('E10001 把后端原文带上（点名没有已排期任务）', () => {
    expect(describePdfExportError('E10001', '计划没有已排期的任务，无法导出 PDF'))
      .toBe('导出失败：计划没有已排期的任务，无法导出 PDF')
  })

  it('E10001 无原文时给默认文案而不是空提示', () => {
    expect(describePdfExportError('E10001', '')).toContain('没有已排期的任务')
  })

  it('E10005 提示重试并点出中文字体排查方向（字体缺失后端只回通用码）', () => {
    const text = describePdfExportError('E10005', '服务异常')
    expect(text).toContain('请稍后重试')
    expect(text).toContain('中文字体')
  })

  it('未知错误码保留码值与原文，便于报障定位', () => {
    expect(describePdfExportError('E99999', '奇怪的错')).toBe('导出失败（E99999）：奇怪的错')
    expect(describePdfExportError('E99999', '  ')).toBe('导出失败（E99999）')
  })
})

describe('pdfExportSavedText', () => {
  it('带文件名与 KB 体积，不足 1KB 不进位成 0', () => {
    expect(pdfExportSavedText('gantt-1-20261228-040000.pdf', 300))
      .toBe('已导出 gantt-1-20261228-040000.pdf（1 KB）')
    expect(pdfExportSavedText('gantt-1.pdf', 204800)).toBe('已导出 gantt-1.pdf（200 KB）')
  })
})
