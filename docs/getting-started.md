# 开始使用

## Windows 一键部署

启动 Docker Desktop 并切换到 Linux amd64 容器模式。在仓库根目录运行：

```powershell
.\start.ps1
```

如果 Windows PowerShell 因本机执行策略拒绝运行 Git 检出的脚本，可使用 `powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\start.ps1`，策略仅应用于该进程。

脚本生成 Git 忽略的 `.env.onboarding`，检查 Web 端口，准备 MinIO 镜像并构建应用，然后启动独立的 `knowledge-assistant-onboarding` Compose 项目。首次构建需要访问镜像仓库、Maven 仓库、Node.js 下载源、npm Registry 及 IK 安装包下载源。构建镜像提供 JDK 和 Maven，Maven 自动准备 Node.js 和 npm。MinIO 初始化镜像提供 ILM 所需的 Python。PostgreSQL、Redis、Elasticsearch 和 MinIO 使用该项目的持久化卷。MinIO 初始化服务沿用 `staging/` 两天过期规则，发现冲突时停止启动并保留现有规则。数据库由应用启动时的 Flyway 迁移初始化。

已有匹配的 MinIO 本地镜像会直接复用。否则，脚本从固定的 MinIO Server 和 mc 上游 GitHub 提交获取源码，校验 SHA-256 后在 Docker 中编译。首次构建还需访问 GitHub 和 Go 模块下载源。

全新环境需要下载基础镜像和构建依赖，并编译 MinIO 和应用。耗时受网络、CPU 和磁盘速度影响。一次 Windows Docker Desktop 验收使用了独立的 Linux amd64 Docker Engine 29.10.0，起始镜像、构建缓存和数据卷均为空。三次脚本执行合计约 21 分钟，包含两次仓库认证失败及其后续续跑，且续跑保留了当次下载的层和构建产物。

该引擎可用资源为 8 个逻辑 CPU、约 7.7 GiB 内存，验收后引擎报告镜像约 4.3 GB、构建缓存约 8.8 GB。以上为一次实测，耗时和资源占用会随环境变化。请为镜像、构建缓存和持久化数据预留磁盘空间。

应用健康检查通过后，脚本打开 `http://127.0.0.1:8080/`。使用 `-NoBrowser` 可跳过打开浏览器。端口被占用时可调整 `.env.onboarding` 中的 `KA_WEB_PORT`。基础设施端口仅在 Compose 网络内可达。

保留 `.env.onboarding` 以复用凭据，并与数据卷一起备份。脚本在检测到已有部署资源而配置缺失时会停止。原有 IDEA 开发环境继续使用下文的配置及项目。

首次启动时，脚本会提示在线调用可能产生费用，并可能将问题与文档内容发送给阿里云百炼。输入 `YES` 确认后，按提示输入百炼 API Key。密钥输入不会回显。确定后启用 Chat、Embedding、导入 Worker 、Rerank 和联网研究。使用联网研究前，在百炼 MCP 广场开通 WebSearch 和 WebFetch。

- 输入 `NO` 可继续启动，在线模型、Worker、重排和联网研究保持关闭。授权提示直接回车、密钥输入留空或按 Ctrl+C 可取消交互。
- 后续运行 `./start.ps1` 会复用已保存的授权或关闭状态。新版沿用已有的授权记录。旧版记录可通过 `-ConfigureModel` 更新，以启用重排和联网研究。
- 运行 `./start.ps1 -ConfigureModel` 可启用在线模型或更换密钥。重新确认并输入有效格式的密钥后才替换已保存的配置。在该流程中拒绝或取消会保留原配置。
- 运行 `./start.ps1 -RevokeModelAuthorization` 会停止旧应用容器、清除本地密钥，并以在线模型和 Worker 关闭的配置启动。该操作只撤销本部署的授权。若要作废密钥本身，请在阿里云百炼控制台处理。

密钥和授权一起原子写入 Git 忽略的 `.onboarding-model/online.properties`。文件以明文保存在 Windows 本地，通过只读绑定挂载交给 Spring。Compose 环境变量只携带配置路径和非敏感版本号，`docker inspect` 可看到挂载路径。能读取宿主机文件或可通过 Docker 访问容器文件的用户仍可读取密钥。请限制该目录的访问权限，并避免分享配置文件。脚本仅检查密钥格式，实际可用性由后续在线调用验证。

### 一键部署故障排查

- 构建在 Docker Hub 匿名认证或镜像下载阶段超时时，检查 Windows 与 Docker Linux 引擎到 `auth.docker.io` 和镜像仓库的网络。两侧的网络路径可能不同。恢复构建客户端和引擎所需的网络访问后，重新运行 `.\start.ps1`，保留已生成的配置和数据卷。
- 如脚本提示 Web 端口不可用，调整 `.env.onboarding` 的 `KA_WEB_PORT` 后重试。若应用仍未启动，先用 `docker ps -a --filter label=com.docker.compose.project=knowledge-assistant-onboarding` 查看容器状态，再检查失败容器的日志。MinIO 初始化报告规则冲突时，按 [MinIO 生命周期说明](../infra/minio/README.md) 核对 Bucket 和现有规则。
- 可在应用容器内对 `https://dashscope.aliyuncs.com/compatible-mode/v1/models` 发起不带凭据的 HTTPS GET。证书校验通过且收到 HTTP 401 表明 DNS、TCP 和 TLS 路径已连通。密钥有效性与真实 Chat、Embedding 调用仍需另行验证。

## 环境与基础设施

准备 JDK 21、Maven 3.9、Docker 与 Compose v2。执行 MinIO 生命周期脚本还需 Python 3。[Compose](../compose.yaml) 使用 PostgreSQL 17 / pgvector 0.8.0（固定 digest）、Redis 7.4.11、Elasticsearch 8.18.0 / IK 8.18.0，以及本地 MinIO 镜像。ES 构建需要获取基础镜像和 [IK 安装包](../infra/elasticsearch/Dockerfile)。Compose 将 PG、Redis、ES、MinIO API 和控制台分别绑定到回环地址的 5432、6379、9200、9000、9001 端口。

### 首次部署

1. 已持有可信且匹配的本地镜像时可直接使用。历史归档 `minio-RELEASE.2025-09-07T16-13-09Z.tar` 的公开再分发状态为 **NOT READY**，原[百度网盘地址](https://pan.baidu.com/s/1edkb6uC5-KM-d_WkutpRMQ?pwd=n2ua)和提取码 `n2ua` 保留供核对。已有归档可按 [MinIO 镜像交付说明](../infra/minio/README.md#下载校验与导入)校验 SHA-256 后执行 `docker load`，并确认镜像标签为 `knowledge-assistant-minio:RELEASE.2025-09-07T16-13-09Z-local`、架构为 `linux/amd64`。
2. 在仓库根目录将 [`.env.example`](../.env.example) 复制为 `.env`，替换基础设施占位凭据。已有环境保留实际凭据。
3. 从仓库根目录启动基础设施，等待服务健康。MinIO 使用已导入的镜像，`--build` 用于 Compose 中配置了构建的 Elasticsearch 服务。

   ```powershell
   docker compose config --quiet
   docker compose up -d --build --wait
   docker compose ps
   ```

4. 打开 MinIO 控制台 `http://127.0.0.1:9001`，使用 `.env` 中的 MinIO 凭据登录，在 **Buckets** 页面创建默认 Bucket `knowledge-assistant`。已有环境复用与应用配置一致的 Bucket。
5. 配置并检查 `staging/` 两天生命周期。若使用自定义 Bucket，将下方名称替换为应用配置中的值。[规则与冲突处理](../infra/minio/README.md#配置-staging-生命周期)

   ```powershell
   python infra/minio/configure-staging-ilm.py --bucket knowledge-assistant
   python infra/minio/configure-staging-ilm.py --bucket knowledge-assistant --check
   ```

   检查结果应包含 `verified=true`、`prefix=staging/` 和 `expireDays=2`，然后继续配置应用。

## 应用配置与启动

从仓库根目录启动并启用 `local` Profile 时，Spring Boot 读取 Git 忽略的 `config/application-local.yml`，用其中的配置覆盖内置默认值。首次配置可将 [配置样例](../config/application-local.yml.example) 复制到这个路径。已有文件请保留，按需合并到现有的 `spring` 和 `assistant` 节点，同一级配置键只保留一份。

### 基础启动

在个人 YAML 中填写 PostgreSQL 密码及 MinIO 访问密钥和秘密密钥，分别对应 Compose `.env` 中的 `KA_INFRA_PG_PASSWORD`、`KA_INFRA_MINIO_USER` 和 `KA_INFRA_MINIO_PASSWORD`。也可保留样例中的变量引用，将这些变量设在启动应用的终端或 IDEA Run Configuration 中。Compose 的 `.env` 只供 Compose 读取，Spring Boot 进程需要单独获得这些值。

| 配置 | 继承的本地默认值 |
| --- | --- |
| PostgreSQL | `jdbc:postgresql://localhost:5432/ka`，用户 `ka`，Flyway 启动时迁移 |
| Redis | `localhost:6379`，用于登录会话 |
| Elasticsearch | 已启用，端点为 `http://localhost:9200` |
| MinIO | `http://localhost:9000`，Bucket 为 `knowledge-assistant` |
| 应用 | 端口 `8080`，导入 Worker 和在线模型关闭 |

仅基础启动时，将 `assistant.model.online-authorized` 设为 `false`。使用默认在线配置前，确认允许向百炼发送数据并承担费用，然后在百炼控制台的 API Key 页面创建 Key，只在 `assistant.bailian.api-key` 填写一次，并保留样例中的授权设置。Chat、Embedding、导入 Worker、Rerank 和联网研究随授权启用。默认使用 `qwen-plus`、`text-embedding-v4`（1024 维）和 `qwen3-rerank`。已有个人配置中的组件级 Key、开关和地址优先，若要继承新默认值，请删除这些旧覆盖。

在线测试仍需单独满足对应授权条件，Embedding 基线测试还需设置 `assistant.embedding.baseline-authorized: true`。

### 联网研究

使用联网研究前，在百炼 MCP 广场开通 WebSearch 和 WebFetch。默认使用 `dashscope.aliyuncs.com` 的公共 Streamable HTTP 端点，并复用百炼 Key。如果控制台为你的账号或地域提供其他地址，使用下方自定义配置。[百炼 MCP 文档](https://help.aliyun.com/zh/model-studio/mcp-introduction/)

使用自定义服务时，可在 `spring.ai.mcp.client.streamable-http.connections.web-search` 和 `web-fetch` 下分别填写 `url`（协议和主机，可带端口）与 `endpoint`（例如 `/mcp`），并在 `assistant.mcp.web-search.token` 和 `assistant.mcp.web-fetch.token` 下分别填写服务商提供的 Bearer Token。

### 启动应用

```powershell
mvn spring-boot:run "-Dspring-boot.run.profiles=local"
```

### IDEA + Vite 开发

在 IDEA 中运行 Spring Boot 主类，启用 `local` Profile，或使用上面的 Maven 启动命令。后端监听 8080。另开终端启动前端：

```powershell
cd frontend
npm ci
npm run dev
```

打开 `http://localhost:5173/`。Vite 将同源 `/api/` 请求转发到 8080。前端开发建议使用与 Maven 打包相同的 Node.js 22.16.0 和 npm 10.9.2。

### JAR 和 Docker 镜像

从仓库根目录执行：

```powershell
mvn -DskipTests package
java -jar target/knowledge-assistant-0.0.1-SNAPSHOT.jar --spring.profiles.active=local
```

正式打包在 `prepare-package` 下载固定版本的 Node.js 和 npm，使用锁文件执行 `npm ci` 并构建 Vue。应用入口为 `http://localhost:8080/`。普通 `mvn compile` 和 `mvn test` 不运行前端构建。仅生成后端 JAR 时使用 `mvn -DskipTests -DskipFrontend package`。

```powershell
docker build -t knowledge-assistant:local .
.\start.ps1
```

`docker build` 可单独验证应用镜像构建。`start.ps1` 会自行通过 Compose 构建和启动应用及基础设施，可直接执行。最终用户只需 Docker Desktop。

### 真实模型人工验收

使用一键部署时运行 `.\start.ps1 -ConfigureModel`，确认费用及数据发送后输入 `YES`，再隐藏输入阿里云百炼 API Key。脚本保存授权并启用 Chat、Embedding、导入 Worker 和重排。使用 JAR 时通过上文的 Git 忽略配置设置 `assistant.bailian.api-key` 和 `assistant.model.online-authorized=true`，核对模型名称、端点及 1024 维后用 local Profile 启动。随后按下文注册、建库、导入并等待发布，再验证检索和带引用问答。完成后，一键部署可运行 `.\start.ps1 -RevokeModelAuthorization`，JAR 部署可关闭个人配置中的模型授权及 Worker 后重启。

## 首次使用与排查

1. 打开 `http://localhost:8080/`，注册并登录，进入「知识库」创建和选择知识库。
2. 启用并配置导入 Worker 后上传一份不超过 2 MiB 的 UTF-8 Markdown 或 TXT，等待任务完成及索引发布。
3. 在「检索」尝试 BM25。配置 Embedding 后可使用向量与混合检索，另行配置 Rerank 后可使用混合重排。
4. 在「问答」基于已发布文档提问，确认引用可打开正文，再追问同一主题。

- **登录或写请求失败**。确认 Redis 可用；直接调用 API 的客户端需保留 Session Cookie，并使用 `GET /api/v1/auth/csrf` 返回的令牌及对应请求头。
- **PG 密码错误**。修改 Compose 变量只影响新卷初始化，已有库需使用其实际密码。
- **导入长时间排队或失败**。检查 Worker 开关、导入任务状态、Bucket 权限、ES / IK 和 Embedding 配置。文件上传成功只表示已接收，待索引发布后才能检索。
- **MinIO 镜像缺失**。确认当前 Docker context 已导入与 Compose 标签一致的镜像，并按[镜像交付说明](../infra/minio/README.md)复核归档。

MinIO 镜像仅用于本地学习与开发，不推荐用于公网生产部署。Compose 的 Elasticsearch 关闭认证，prod Profile 的 Session Cookie 要求 HTTPS。

## 体验长期记忆

登录后打开「记忆」，手动添加一条偏好并开启总开关。新增、编辑、启停和删除均可在关闭在线模型的情况下体验。要查看实际注入，请在获准调用线上模型后，进入有已发布文档的知识库，在多轮会话里提出既能命中文档、又与记忆相关的问题。成功且可回答时，查看当轮 Memory Trace，刷新后可从历史消息再次查看。V20 升级会关闭已有账号的总开关，并保留原条目与历史快照。重新开启前请阅读页面和[长期记忆说明](core-features.md#长期记忆)中的模型数据使用范围。主题向量可逐条恢复或手动补齐一批，生成状态在「记忆」页查看。多轮问答优先语义匹配主题，并在语义不可用等情况下按当前问题匹配关键词。

如需比较总开关关闭与开启时的行为，请复用测试账号已有的已发布文档，并在两个新会话中各提交一次同样的问题。关闭 Query Rewrite、Rerank 和导入 Worker。默认多轮检索使用 HYBRID_RRF，两次成功且可回答的请求预计共调用 2 次检索 Embedding 和 2 次 Chat。开启记忆的一轮若存在有效主题向量，可能额外调用 1 次记忆查询 Embedding。刷新、轮询及查看历史预计新增 0 次模型调用。若检索失败或证据不足，实际 Chat 次数可能更少。

## 专题学习

登录后打开「专题学习」，选择已有已发布资料的知识库，填写主题和可选学习目标。默认 FIXED 按计划检索。DYNAMIC 在初始检索后可调用只读工具补查，可能耗费更多时间和 Token。

提交后页面轮询任务进度。可取消活动任务，在历史中打开报告和执行 Trace，或以历史任务为起点重新学习。报告中的引用可回查当前仍可访问的证据。资料下架、索引更新或知识库删除后，历史报告仍可查看，原引用可能无法打开。报告校验覆盖结构与引用合法性，知识断言请结合原文核对。

## 通过 API 浏览本地 Git 仓库

本地 Git 接入默认关闭。将以下配置加入应用加载的个人配置文件，填写实际登录账号的用户 ID 和服务端可读取的仓库绝对路径。仓库需包含自己的 .git 目录，Git 可执行文件可用绝对路径或应用进程 PATH 中的命令名。

```yaml
assistant:
  git:
    enabled: true
    allowed-user-ids: [42]
    repositories:
      interview-lab:
        name: 面试练习
        path: 'D:/develop/repository/backend-interview-lab'
    executable: git
    command-timeout: 5s
    max-output-bytes: 8388608
    snapshot-ttl: 15m
    snapshot-capacity: 256
```

沿用 Session Cookie 和 POST 请求的 CSRF 令牌。仓库列表只返回配置键和显示名称。

| 请求 | 参数及响应 data |
| --- | --- |
| GET /api/v1/git-repositories | 返回仓库列表，包含 repositoryKey 和 name。 |
| POST /api/v1/git-repositories/{repositoryKey}/snapshots | 无请求体。返回 snapshotId、repositoryKey、branch、commitSha 和 expiresAt。 |
| GET /api/v1/git-snapshots/{snapshotId}/entries | 可选查询参数 path，省略或为空时浏览根目录。返回当前目录下的子目录和 Markdown 文件。 |
| POST /api/v1/git-snapshots/{snapshotId}/manifest:preview | 请求体示例 `{"paths":["专题","说明.md"]}`。递归展开目录，按相对路径去重并返回文件清单。空字符串代表根目录，最多传 256 条选择。 |

条目包含 path、directory 和 sizeBytes，目录的 sizeBytes 为 null。路径区分大小写，使用 / 分隔。浏览使用创建快照时的提交，分离 HEAD 时 branch 为 HEAD。预览最多包含 30 个 Markdown 文件，单文件大小沿用上传限制，默认为 2 MiB。快照存于应用内存，过期或重启后需重新创建。若固定提交已被外部 Git 操作清理，应用会返回仓库不可读。预览只生成清单。

### IDEA 本地启动

使用 Java 21，从项目根目录运行 `KnowledgeAssistantApplication`，在 Run Configuration 选用 `local` Profile。将上面的配置合并到个人 `config/application-local.yml` 的 `assistant` 节点，仓库路径填本机实际位置。在 IDEA 使用的环境中执行 `git --version`，也可显式配置 Git 可执行文件。重启后，用允许列表内的账号打开知识库文档页，检查「从 Git 导入」能列出仓库和 Markdown 文件。仅验证浏览时可保持模型与 Worker 关闭。

### Docker 部署

应用镜像包含 Git，以 UID/GID `10001:10001` 运行。进程需要遍历仓库目录并读取 `.git` 和 Git 对象。使用只读 bind mount，配置中的仓库路径填写容器路径。应用只对配置解析后的具体仓库路径设置信任，宿主仓库及全局 Git 配置无需改动。仅将管理员信任的仓库交给应用。

在个人部署配置中给 app 服务增加以下 Compose 覆盖。将本地 `config/git/application-secrets.yml` 设为上面示例的配置并改用 `/repositories/interview-lab`。同时保留现有模型配置文件，按原部署的 Compose 项目名、环境文件及文件顺序操作，将个人覆盖文件放在最后。

```yaml
services:
  app:
    volumes:
      - type: bind
        source: ../backend-interview-lab
        target: /repositories/interview-lab
        read_only: true
        bind:
          create_host_path: false
      - type: bind
        source: ./config/git/application-secrets.yml
        target: /run/ka/git-import.yml
        read_only: true
        bind:
          create_host_path: false
    environment:
      SPRING_CONFIG_ADDITIONAL_LOCATION: file:/run/ka/online.properties,file:/run/ka/git-import.yml
```

启用前可通过相同 Compose 参数运行 `run --rm --no-deps --entrypoint sh app -c 'id && git --version && git -c safe.directory=/repositories/interview-lab -C /repositories/interview-lab rev-parse --verify HEAD'`。确认应用账号可读后，重建 app 服务并检查允许账号能浏览仓库。如果已通过 `start.ps1` 启动一键部署，可在项目根目录执行下列命令，其中最后一个 `-f` 指向实际保存的个人覆盖文件。

```powershell
docker compose --project-name knowledge-assistant-onboarding --env-file .env.onboarding -f compose.yaml -f compose.onboarding.yaml -f compose.git.local.yaml up -d --build --no-deps app
```

保持 `assistant.git.enabled: false` 或省略个人 Git 覆盖即可使用默认关闭状态。
