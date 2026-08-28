# 宠它一生

宠物数字纪念平台，当前按“模块化单体 API + 独立 Worker + 多端前端”的技术方案实施。

## 当前进度

第一阶段工程底座已开始落地：

- Maven 单仓库和 Java 21 构建基线；
- pnpm 工作区、原生小程序入口和三个独立 Vite Web 应用；
- `platform-common`、`memorial`、API、Worker 模块边界；
- PostgreSQL 16 迁移、Outbox、异步任务、审计和幂等表；
- 统一 `request_id` 成功/错误契约及 OpenAPI；
- 自主创建纪念空间的最小垂直切片；
- 原生小程序微信登录、机构邀请认领、自主创建、资料、媒体、时间线、分享和留言治理入口；
- 小程序/后台账号服务端会话、refresh token轮换和注销；
- 后台高权限账号TOTP二次验证基础、组织/门店/员工表和会话审计；
- 宠物个性化文本 AES-256-GCM 加密存储；
- 数据库锁定的24小时写请求幂等；
- 单元、API契约和 PostgreSQL 集成测试；
- Docker Compose、生产型多阶段镜像和 GitHub Actions。

详细运行方式见 [本地开发运行手册](deploy/runbooks/LOCAL_DEVELOPMENT.md)，产品与技术依据位于 `doc/`。

## 目录

```text
apps/api                 Spring Boot 在线 API
apps/worker              数据库任务表 Worker
apps/miniapp             原生微信小程序
apps/public-web          NFC/二维码访客移动 H5
apps/institution-web     机构工作台
apps/operations-web      平台运营后台
backend-modules          领域模块和平台公共基础
contracts                OpenAPI 与后续事件契约
database                 Flyway 迁移和本地种子
deploy                   容器、环境和运行手册
tests                    跨模块 E2E、安全、性能测试入口
doc                      PRD、技术方案、视觉规范和原型
```
