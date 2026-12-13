import { computeLayout, type LayoutInput } from '../utils/layout'

/**
 * 布局 Worker（T-S3-03，设计 §9.3）。
 *
 * <p>布局计算要遍历全部行：5000 行 × 几次算术 ≈ 1ms，但在低端机上
 * 加上 JSON 序列化与主线程的布局计算，可能吃掉一帧。放进 Worker 后
 * 主线程只负责画。
 *
 * <p>结果里带 {@code Map}：Map 可结构化克隆，postMessage 传得过去。
 */
self.onmessage = (event: MessageEvent<LayoutInput>) => {
  const result = computeLayout(event.data)
  self.postMessage(result)
}
