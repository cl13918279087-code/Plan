# 投产分时计划系统 · 前端

Vue 3 + TypeScript 5 + Vite 5 + Pinia + Vue Router。甘特图**自研 Canvas 渲染**，
不引第三方甘特库（架构 ADR-03）。

## 目录结构（设计 §9.1）

```text
cutplan-web/src/
├── api/            接口封装：client.ts（axios 拦截器）+ 按模块一个文件
├── stores/         Pinia：planStore / taskStore / ganttStore / wsStore
├── components/     gantt/ tree/ editor/ common/
├── composables/    useDrag / useVirtualScroll / useResizeObserver
├── workers/        layout.worker.ts / formula.worker.ts
├── views/          PlanListView / GanttView / TaskTableView / …
└── utils/          time.ts（刻度换算）/ color.ts / perf.ts
```

## 本地启动

```sh
# 依赖安装走华为云 npm 镜像：官方源在国内要 9 分钟，镜像 2 秒
npm install --registry=https://repo.huaweicloud.com/repository/npm/
npm run dev        # http://localhost:5173
```

后端没起来也能看：**dev 模式内置 Mock**（`mock/index.ts`，只覆盖已实现的接口，
未覆盖的返回 404 而不是静默空数据）。后端起来后把 `VITE_API_TARGET` 指向它即可：

```sh
VITE_API_TARGET=http://localhost:8080 npm run dev
```

> Mock 只在 dev 生效：它是 vite 插件，生产构建里根本不存在这段代码。
> 否则某个环境忘了配后端，页面却显示着一份假数据，等到投产窗口才发现。
>
> 想看大树的样子：`MOCK_TASK_COUNT=5000 npm run dev`。

## 构建与类型检查

```sh
npm run typecheck   # vue-tsc --noEmit
npm test            # vitest（jsdom）
npm run build       # 类型检查 + 产物打包到 dist/
npm run preview     # 本地预览构建产物
```

构建产物是纯静态文件，可直接丢到网关后面；路由用 hash 模式，不需要服务端做 history 回退。

## 约定

- **接口基址 `/api/v1`**，统一包装 `{ code, message, data, traceId }`；前端只按 `code` 分流，
  不解析 `message` 文案。
- **错误类型分三种**（见 `api/client.ts`）：`ApiError`（一般失败）、`ValidationError`（400）、
  `ConflictError`（409 版本冲突）。冲突界面要给「用我的 / 用他的 / 取消」三种处理，
  不能退化成一句错误提示。
- **时间换算集中在 `utils/time.ts`**，禁止组件内各算各的；刻度切换必须保持视窗中心时间不变。
- **任务数据只存一份**：`taskStore.byId` 是唯一数据源，树结构与扁平行序由它派生。
