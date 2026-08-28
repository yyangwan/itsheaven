# 本地开发运行手册

## 前置条件

- Java 21
- Maven 3.9+
- Docker Desktop（运行 PostgreSQL/Redis 和集成测试）
- Node.js 22、pnpm 11、微信开发者工具

## 启动基础设施

1. 将 `.env.example` 复制为 `.env`。
2. 设置本地数据库密码。
3. 生成32字节数据加密密钥：`openssl rand -base64 32`。
4. 启动基础设施：`docker compose up -d postgres redis`。
5. 导入本地开发用户：`docker compose exec -T postgres psql -U itsheaven -d itsheaven < database/seeds/local.sql`。

## 启动与验证

后端测试：

```text
mvn verify
```

API：

```text
mvn -pl apps/api -am spring-boot:run
```

Worker：

```text
mvn -pl apps/worker -am spring-boot:run
```

健康检查：`GET http://localhost:8080/actuator/health`。

前端与小程序类型检查：

```text
pnpm typecheck:web
```

Web生产构建（同时执行小程序TypeScript检查）：

```text
pnpm build:web
```

纪念空间接口只接受服务端签发的 Bearer 会话，不再信任 `X-Actor-Id`。

## 启动微信小程序

1. 使用微信开发者工具导入 `apps/miniapp`。
2. 本地联调保持 `apps/miniapp/config.ts` 中 API 地址为 `http://127.0.0.1:8080`，并在开发者工具中关闭合法域名校验。
3. 本地后端默认 `APP_WECHAT_LOGIN_MODE=local`，`wx.login` 的真实临时code仍会进入本地身份适配器。
4. 生产构建前把 API 和访客H5地址替换为已备案的 HTTPS 域名，开启合法域名校验，并在服务端配置 `APP_WECHAT_LOGIN_MODE=wechat`、appid和appsecret。
5. appsecret 只能存在于服务端密钥管理中，不得写入小程序配置、代码、日志或构建产物。

## 创建纪念空间

```http
POST /api/v1/memorials
Authorization: Bearer <owner_access_token>
Idempotency-Key: create-tuantu-001
Content-Type: application/json

{
  "name": "团团",
  "species": "CAT",
  "death_date": "2026-08-20",
  "epitaph": "永远想念你"
}
```

重复提交相同幂等键和正文只返回第一次创建的纪念空间；同一幂等键配不同正文返回 `409 IDEMPOTENCY_KEY_REUSED`。
