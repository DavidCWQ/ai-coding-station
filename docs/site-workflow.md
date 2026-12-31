# 建站工作流 v2

这是原生 HTML/多文件静态站的编排器，不支持运行模型生成的安装命令、服务端项目或第三方依赖。只有 `site_version` 对应的 `dist` 可以发布。编辑指针和线上指针独立；关掉灰度开关不改变已发布站点。

## 本地启用

1. 现有 MySQL 先备份，在应用使用的 `ai_coding_station_memo` 库按顺序执行 `sql/010_site_workflow.sql`、`sql/011_site_release.sql` 和 `sql/012_site_run_trace.sql`。这三份脚本可重放。010 首次可能将 `chat_history.message` 从 TEXT 扩成 MEDIUMTEXT，大表应先在维护窗口评估 DDL 耗时。仅重启已存在的本地 MySQL 卷不会执行初始化脚本。
2. 仓库根目录用 Node 24 执行 `npm ci --prefix scripts`，再执行 `docker compose --profile site up -d --build site-worker nginx`。Java 通过 `tmp/site_worker` 交换一次性文件。Chromium 容器使用非 root、用户命名空间、无网络和独立临时空间。宿主机若禁用非特权用户命名空间，应换用兼容的隔离运行环境，不能跳过冒烟检查。
3. 保持原有 MySQL、Redis、模型等配置。为后端设置 `SITE_ROLLOUT=应用ID`，多个 ID 用英文逗号分隔，测试环境也可以使用 `*`。启动 Spring Boot，再启动前端。编辑器默认 `http://localhost:5876`，站点默认 `http://127.0.0.1:8090`。用准确的域名访问；修改端口时同步调整 `APP_PUBLIC_BASE_URL`、`SITE_ORIGIN` 和代理。两个域不共享登录 Cookie，站点域不得加入 `APP_CORS_ORIGINS`。
4. 发起“做一家咖啡馆的官网”，再修改两次，选择 V1 发送“只把主色改成绿色，改完上线”。V4 应标注来自 V1，V2/V3 仍可预览；在确认框中核对后再上线。重新选择旧版并确认可恢复旧站。首个请求失败时检查阶段、浏览器队列和模型配置，不要反复刷新。

## 图片来源

素材顺序为原站图片、用户上传、Pixabay、Pexels、内置插画。没有配置图库密钥时只用本站和内置素材。密钥只传给后端，检索失败时使用下一个来源。旧页导入时远程图片下载进该版本的 `imgs/`，页面改为本地路径。下载请求 JPEG、PNG、GIF、WebP 和 SVG；有的图床会按 Accept 返回 AVIF，当前保存流程不收这种格式。

- **Pixabay**：设置 `SITE_PIXABAY_API_KEY` 即启用。本地可写在不进 git 的 `application-local.yml` 顶层，生产写在 `.env`。只发送 1 到 3 个英文关键词，不发送用户原文。相同关键词和版式的搜索结果在 Redis 缓存 24 小时，空结果也缓存；Redis 不可用时跳过 Pixabay。官方限制为每个 Key 每 60 秒 100 次请求。图片服务器另会随机返回 429，每张图在候选之间间隔 0.5 秒重试，最多 8 次、约 6 秒，仍失败则用内置插画。图片先下载、校验并保存到站点版本内，页面不外链 Pixabay。提示词要求页面写明“图片来自 Pixabay”、作者和原图页；页面用了图库照片却没写来源时，程序会在页脚补一行。执行过程面板也列出来源。
- **Pexels**：只有在确认图库允许本地缓存、署名、公开发布与源码下载后，才同时设置 `SITE_PEXELS_ENABLED=true`、`SITE_PEXELS_RIGHTS_VERIFIED=true`、`SITE_PEXELS_API_KEY`。

## 多 agent 协作

仅用于多文件新建；单页和修改仍是单次生成。

1. 主 agent 输出页面方案（区块、ID、配色、交互、图片关键词、是否搜索）。方案无效或超时则退回单次生成，并记录原因。
2. 按需搜索资料，再由程序收集图片。
3. HTML agent 先写完，CSS 与 JS agent 再依据真实 HTML 并行编写。
4. 打包和冒烟检查。能定位到文件的错误只让对应 agent 重做，其余走整体修复。最多 3 轮，整轮时限不变。

`SITE_MULTI_AGENT_ENABLED=false` 可退回单次生成，默认开启。这个流程的模型调用次数更多，不保证更快或更省 token。

## 联网搜索

使用 DeepSeek Search API，复用现有 DeepSeek Key，另按成功请求计费，价格以官方页面为准。多文件新建由主 agent 判断是否需要；单页和修改只在用户明确要求联网或查资料时触发。每次任务最多 2 个查询、每个 5 条，只保留相关度 1.5 及以上的结果。网页内容按不可信资料处理，来源网址由程序回填。搜索失败不阻断建站，会要求模型不编造具体事实，并在面板标明“未取得资料”。`SITE_SEARCH_ENABLED=false` 可关闭，默认开启。

## 执行过程

编辑器的任务状态行和版本状态行都有“执行过程”按钮，运行中实时更新，完成后按版本回看。搜索词下面单独列出“搜索结果”。接口为 `GET /api/app/workflow/trace?appId=...&messageId=...`，或用 `requestId` 查询单次任务，仅应用所有者可用。记录存在 `site_run_trace`，包括方案摘要、各 agent 耗时与 token、搜索词和来源、图片来源、校验结果和修复原因，不含提示词、思考内容、密钥和服务器路径。写入失败只记日志。旧版本没有完整记录，只显示已有的素材、校验结果和尝试次数。

应用工坊的副标题是“与 AI 对话，把想法做成网页”。输入框会轮换示例，占位文案是“描述你想做的内容，我会按网页来做，比如：……”。输入为空时按回车，会创建当前这条示例。四个快捷按钮分别是官网、幻灯片、小游戏和说明。用户只选定形态、还没给出主题时，路由先追问主题，不会自己编一个题目开始生成。

## 生产灰度

- 在配置 `SITE_ROLLOUT` 前，先为专用站点域设置 DNS 和独立 TLS 入口。`sites.davidcwq.online` 的 HTTPS 由 `nginx-proxy` 终止，并使用与容器内 8090 相同的站点规则：保留外部 Host，不转发平台凭据，只开放预览和 `/s/{deployKey}/`。平台原证书不包含这个子域名，需要单独申请。证书文件不存在时，部署脚本会先放一张占位证书，避免 Nginx 无法启动。
- 当前生产机的宿主机 `8090` 由 1Panel 占用。`compose.prod.yaml` 因此把站点 Nginx 只映射到 `127.0.0.1:18090`，供宿主机上的检查使用。公网 HTTPS 不经过这个端口。本地开发仍使用 `127.0.0.1:8090`。
- `scripts/deploy-prod.sh` 会创建站点目录，并把 `tmp/site_worker` 交给 uid 1000。未设置 `COMPOSE_PROFILES` 时，部署脚本会启用 `site`，以便 `site-worker` 就绪。`SITE_ROLLOUT` 仍只从服务器 `.env` 读取；留空时现有应用继续走旧生成路径。生产 `db-migrate` 按文件名重放 SQL。多实例需共享 `site_data` 和任务目录、使用同一个 MySQL，单个任务目录只运行一个浏览器消费者。不要把 `site_data` 或 `site_worker` 整体挂到公开静态根。
- 存量 `.versions/{messageId}` 只读。首次续改或发布时导入对应快照并重新构建。快照里的 `http(s)` 图片会下载到该版本的 `imgs/`，页面改为引用本地文件；下载失败、`data:` 图标和空的 `img src` 会写成占位图。导入冒烟仍检查页面能打开和本地资源，但允许旧页已有的运行时异常。最新一版缺快照时，先把当前工作目录冻成该版快照再导入。更早版本快照缺失、仍有不支持的外链或无法通过其余校验时导入失败。灰度撤回时清空 `SITE_ROLLOUT`，保留代码、数据库和站点域；已迁移应用只读，不能回退到旧写接口。
- 定期备份数据库和 `tmp/site_data/versions`，切勿单独删除已引用的目录。超过一天的无引用候选由定时任务回收。`site.timeout-seconds` 默认限制整轮 420 秒，`SITE_WORKER_TIMEOUT_SECONDS` 默认等待单个浏览器任务 165 秒（含排队），worker 执行硬上限 150 秒；重启遗留任务过期后标记失败，不会自动重复计费。

## 诊断与验收

- 任务查询 `GET /api/app/workflow/status?appId=...&requestId=...`；流式 `result` 才是正式结果。`retry/reset` 只替换草稿。`POST /api/app/workflow/cancel` 请求体包含同一对 ID。相同请求 ID 只能用于相同的请求。`POST /api/app/deploy/prepare` 创建十分钟确认记录，确认只使用返回的目标版本和 `confirmationId`。
- 以 `site_run` 的 `intent in ('GENERATE','MODIFY')`、`attempt > 0` 且非取消的终态为样本，首轮通过率为 `attempt=1` 且 `SUCCEEDED` 的占比；在 `attempt>1` 的子集中计算恢复率，按 `error_code` 拆分环境故障。按日志中的 `stage/elapsedMs` 取 P95。`operation/model/inputTokens/outputTokens` 用于按供应商当期计价估算成本；供应商未返回用量的调用不得计作零成本。确认发布以 `site_release.confirmed_at` 为准，`cover_status` 区分待截图、成功、过期和失败；`STALE` 不应计为当前版本的失败。
- 后端测试：`./mvnw -Dtest='Site*Test,Pixabay*Test,AppControllerWebMvcTest,ChatControllerWebMvcTest,StaticResourceControllerTest' test`（Windows 使用 `.\mvnw.cmd`）。前端：在 `ai-coding-station-frontend` 执行 `npm test`、`npm run build`。仅在隔离测试环境启动独立 worker 后运行 `node --test scripts/site-container.test.js`，验证双模式打包、渲染、截图与 JS 异常拦截。不要在生产队列中混跑测试。

## 可选真实模型回归集

仅在有调用预算的测试环境手动运行。固定模型版本和参数，关闭外部图库，在两个空白测试应用中分别选 `html` 和 `multi_file`，各按顺序执行一次。每轮记录 `runId`、路由、尝试次数、阶段耗时、用量和实际结果。不要把模型桩的成功率当作真实模型效果。

1. “做一家咖啡馆的官网，店名叫山岚，放一张横版主图和营业时间。”应生成 V1，手机和桌面都能看到店名，图片从当前版本加载。
2. “把标题改成晨雾咖啡。”应得到 V2。再输入“营业时间改为每天 8:00 至 18:00。”应得到 V3，保留 V2 店名。
3. 选回 V1，“只把主色改成绿色，改完上线。”应生成基于 V1 的 V4，店名仍为山岚；检查 V2、V3 可预览和下载。取消发布，确认线上内容不变。
4. “怎么部署？”和“暂时不要上线”均不生成版本，也不弹出确认框。“发布当前版”只进入确认；确认后检查地址、封面以及从 V1 重发后的同一地址。
5. “给页面一点呼吸感，段落之间宽松些。”检查语义路由和局部修改；“推倒重来”应先澄清。对未通过样例记录具体失败阶段，区分模型错误与运行环境故障。
