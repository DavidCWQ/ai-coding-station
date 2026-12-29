# 候选站点构建与浏览器验收

`SiteBuilder.build(src, dist)` 只接受新候选目录。构建器检查完整的 `index.html`，
有外置代码时必须同时提供、引用 `style.css` 和 `script.js`。图片放在 `img/`、`imgs/`、
`images/`、`assets/` 下；不支持网络图片、绝对路径、模块脚本、CSS 导入和
`image-set()`。使用 `src`、`srcset`、`url(...)` 或字面量引用本地图片。
SVG 限静态绘图元素，不支持脚本、样式或外部引用。

Java 只运行受控的 Node 编译脚本。浏览器任务通过 `site.worker-dir` 下的 UUID
子目录交接：先复制 `dist`，最后原子提交 `request.json`。独立 worker 串行处理，
只提供回环地址下当前任务的静态文件，原子写入 `out/result.json`。Java 读取后
删除任务。超时或不可用均失败，不回退到旧截图脚本。成功才生成候选 `dist` 和
同级的 `dist.sha256`；返回值是此清单的 SHA-256，`digest(dist)` 会从文件重算。

## 容器

- 单实例 `Dockerfile.site-worker`，固定非 root `1000:1000`，`network_mode: none`，
  `read_only: true`，`init: true`，`restart: unless-stopped`，`cap_drop: [ALL]`，
  `no-new-privileges:true`，`seccomp=./scripts/site-worker-seccomp.json`，限制 CPU、
  内存和进程数，提供私有 `/dev/shm` 和可写 `/tmp` tmpfs。不要使用宿主 IPC。
- 宿主只共享 `./tmp/site_worker`，后端挂到 `/app/tmp/site_worker`，worker 挂到
  `/jobs`。目录须允许 worker 列目录和读取任务。默认后端以 root、umask 022
  创建任务，只有单次任务的 `out/` 需要 worker 写入。不要挂载其他应用目录、
  Docker socket 或传入业务密钥。默认后端等待 165 秒，可用
  `site.worker-timeout-seconds` 调整，容器每个任务硬上限 150 秒。
- Linux 宿主需允许非特权用户命名空间。seccomp 白名单参考
  [Playwright 1.58.2 配置](https://github.com/microsoft/playwright/blob/v1.58.2/utils/docker/seccomp_profile.json)，
  针对 amd64/arm64、无额外能力的 worker，允许 Chromium 的命名空间操作和
  glibc 的 `clone3` 回退。不支持沙箱的机器不可用于验收。
- 更新 Playwright 时同步更新锁文件和镜像标签。上线前在目标 Docker 环境运行
  下列检查，必须成功启动沙箱并关闭浏览器：

```sh
docker compose -f compose.site-worker.yaml up -d --build
node --test scripts/site-container.test.js
docker compose -f compose.site-worker.yaml run --rm --no-deps -T \
  -v "$PWD/scripts/site-preview.test.js:/worker/site-preview.test.js:ro" \
  -v "$PWD/ai-coding-station-frontend/public/site-editor.js:/ai-coding-station-frontend/public/site-editor.js:ro" \
  --entrypoint node site-worker --test site-preview.test.js
docker compose -f compose.site-worker.yaml down
```

以上命令仅用于独立测试环境。最后一项用两个回环源模拟编辑器、预览响应并加载真实
`site-editor.js`，检查跨域选区回传，同时验证 worker 的子路径和资源 404。
实际预览注入、发布不注入、Nginx 内部跳转头由 `SiteResourceControllerTest` 验证。

## 本机固定样例

只在本机非 root 环境使用可信测试样例；处理实际生成的页面必须使用隔离容器。
项目根目录执行：

```sh
npm --prefix scripts ci
npm --prefix scripts exec -- playwright install chromium
npm --prefix scripts test
./mvnw -Dtest=SiteBuilderTest -Dsite.test.browser=true test
```

Windows 使用 `.\mvnw.cmd '-Dtest=SiteBuilderTest' '-Dsite.test.browser=true' test`。
集成测试会启动、关闭专用 worker；独立本地联调可单独运行 `npm --prefix scripts run worker`，
使用默认 `./tmp/site_worker`，不要与容器同时消费同一目录。
